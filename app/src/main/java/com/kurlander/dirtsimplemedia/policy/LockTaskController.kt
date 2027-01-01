package com.kurlander.dirtsimplemedia.policy

import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import android.provider.Settings
import com.kurlander.dirtsimplemedia.BuildConfig
import com.kurlander.dirtsimplemedia.LauncherAdminReceiver
import com.kurlander.dirtsimplemedia.MainActivity
import com.kurlander.dirtsimplemedia.security.CaregiverAuthStore

data class PolicyStatus(
    val operatingMode: OperatingMode,
    val isDeviceOwner: Boolean,
    val hasPinConfigured: Boolean,
    val lockTaskEnabledPreference: Boolean,
    val isLockTaskPermitted: Boolean,
    val runtimeLockState: RuntimeLockState,
    val maintenanceRemainingMinutes: Long,
    val offlineWifiEnforced: Boolean,
    val restrictDebuggingPreference: Boolean
)

sealed class PolicyActionResult {
    data class Success(val detail: String) : PolicyActionResult()
    data class Failure(val reason: String) : PolicyActionResult()
}

/**
 * Manages staged, verifiable Device Owner Lock Task mode, UserManager restrictions,
 * offline Wi-Fi enforcement, persistent Home binding, and timed caregiver maintenance.
 * Explicitly verifies real managed Lock Task and never silently falls back to screen pinning.
 */
class LockTaskController(
    context: Context,
    private val authStore: CaregiverAuthStore = CaregiverAuthStore(context),
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val appContext = context.applicationContext
    private val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
    private val activityManager = appContext.getSystemService(ActivityManager::class.java)
    private val userManager = appContext.getSystemService(UserManager::class.java)
    private val wifiManager = appContext.getSystemService(WifiManager::class.java)
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val adminComponent = ComponentName(appContext, LauncherAdminReceiver::class.java)

    fun isDeviceOwner(): Boolean = dpm.isDeviceOwnerApp(appContext.packageName)

    fun isLockTaskPermitted(): Boolean = dpm.isLockTaskPermitted(appContext.packageName)

    fun runtimeLockState(): RuntimeLockState = when (activityManager.lockTaskModeState) {
        ActivityManager.LOCK_TASK_MODE_LOCKED -> RuntimeLockState.LOCKED
        ActivityManager.LOCK_TASK_MODE_PINNED -> RuntimeLockState.PINNED
        else -> RuntimeLockState.NONE
    }

    fun currentBootCount(): Int = try {
        Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
    } catch (_: Exception) {
        -1
    }

    fun isOfflineWifiEnforced(): Boolean = prefs.getBoolean(KEY_OFFLINE_WIFI_ENFORCED, true)

    fun setOfflineWifiEnforced(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_OFFLINE_WIFI_ENFORCED, enabled).apply()
    }

    /**
     * Debugging restriction is ALWAYS disabled in DEBUG builds to protect automated tests/ADB,
     * and requires explicit caregiver opt-in on release builds.
     */
    fun isRestrictDebuggingEnabled(): Boolean =
        !BuildConfig.DEBUG && prefs.getBoolean(KEY_RESTRICT_DEBUGGING, false)

    fun setRestrictDebuggingEnabled(enabled: Boolean): PolicyActionResult {
        if (BuildConfig.DEBUG && enabled) {
            return PolicyActionResult.Failure(
                "Debugging restriction is blocked in DEBUG builds to prevent developer/test lockout."
            )
        }
        prefs.edit().putBoolean(KEY_RESTRICT_DEBUGGING, enabled).apply()
        return PolicyActionResult.Success(
            if (enabled) "Debugging restriction will apply when locked." else "Debugging restriction disabled."
        )
    }

    fun readPersistedPolicy(): PersistedPolicy = PersistedPolicy(
        lockTaskEnabled = prefs.getBoolean(KEY_LOCK_TASK_ENABLED, false),
        maintenanceUntilWallMs = prefs.getLong(KEY_MAINTENANCE_UNTIL_MS, 0L),
        maintenanceBootCount = prefs.getInt(KEY_MAINTENANCE_BOOT_COUNT, -1)
    )

    fun status(): PolicyStatus {
        val owner = isDeviceOwner()
        val hasPin = authStore.isPinConfigured()
        val persisted = readPersistedPolicy()
        val runtime = runtimeLockState()
        val now = clockMs()
        val boot = currentBootCount()
        val mode = LockTaskRules.evaluateOperatingMode(owner, hasPin, persisted, runtime, now, boot)
        val remMs = LockTaskRules.maintenanceRemainingMs(persisted, now, boot)
        val remMin = if (remMs <= 0L) 0L else (remMs + 59_999L) / 60_000L
        return PolicyStatus(
            operatingMode = mode,
            isDeviceOwner = owner,
            hasPinConfigured = hasPin,
            lockTaskEnabledPreference = persisted.lockTaskEnabled,
            isLockTaskPermitted = isLockTaskPermitted(),
            runtimeLockState = runtime,
            maintenanceRemainingMinutes = remMin,
            offlineWifiEnforced = isOfflineWifiEnforced(),
            restrictDebuggingPreference = isRestrictDebuggingEnabled()
        )
    }

    fun enableManagedLockTask(activity: Activity): PolicyActionResult {
        if (!isDeviceOwner()) {
            return PolicyActionResult.Failure("App is not Device Owner. Managed Lock Task is unavailable.")
        }
        if (!authStore.isPinConfigured()) {
            return PolicyActionResult.Failure("Configure a caregiver PIN and save its recovery code first.")
        }
        return try {
            val homeFilter = IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addCategory(Intent.CATEGORY_DEFAULT)
            }
            val homeComponent = ComponentName(appContext, MainActivity::class.java)
            dpm.addPersistentPreferredActivity(adminComponent, homeFilter, homeComponent)
            dpm.setLockTaskPackages(adminComponent, arrayOf(appContext.packageName))
            dpm.setLockTaskFeatures(adminComponent, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)

            if (!dpm.isLockTaskPermitted(appContext.packageName)) {
                return PolicyActionResult.Failure(
                    "DevicePolicyManager did not permit Lock Task for this package. Refusing screen pinning fallback."
                )
            }

            // Stage offline Wi-Fi shutdown before locking down Wi-Fi state changes on API 33+.
            val enforceOffline = isOfflineWifiEnforced()
            if (enforceOffline) {
                safeClearRestriction(ManagedPolicySpec.KEY_DISALLOW_CHANGE_WIFI_STATE)
                disableWifiAsDeviceOwner()
            }

            // Apply package uninstall protection, status bar suppression, Live Caption suppression, and UserManager restrictions.
            dpm.setUninstallBlocked(adminComponent, appContext.packageName, true)
            setLiveCaptionPackagesHidden(true)
            val statusBarOk = try {
                dpm.setStatusBarDisabled(adminComponent, true)
            } catch (_: SecurityException) {
                false
            }
            prefs.edit().putBoolean(KEY_STATUS_BAR_DISABLED, statusBarOk).apply()

            val expected = ManagedPolicySpec.expectedRestrictions(
                sdkInt = Build.VERSION.SDK_INT,
                enforceOfflineWifi = enforceOffline,
                restrictDebugging = isRestrictDebuggingEnabled()
            )
            val failedApply = mutableListOf<String>()
            for (key in expected) {
                try {
                    dpm.addUserRestriction(adminComponent, key)
                } catch (_: Exception) {
                    failedApply.add(key)
                }
            }

            prefs.edit()
                .putBoolean(KEY_LOCK_TASK_ENABLED, true)
                .putLong(KEY_MAINTENANCE_UNTIL_MS, 0L)
                .putInt(KEY_MAINTENANCE_BOOT_COUNT, -1)
                .apply()

            activity.startLockTask()
            val actual = runtimeLockState()
            if (actual == RuntimeLockState.PINNED) {
                activity.stopLockTask()
                return PolicyActionResult.Failure(
                    "Device entered user-exitable screen pinning instead of managed Lock Task."
                )
            }

            val report = verifyPolicyState()
            val warningSuffix = if (failedApply.isNotEmpty()) {
                " Failed restrictions: ${failedApply.joinToString(", ")}."
            } else if (report.warnings.isNotEmpty()) {
                " Warnings: ${report.warnings.size} (see verification report)."
            } else {
                ""
            }
            PolicyActionResult.Success(
                "Managed lockdown applied (Lock Task: $actual, Wi-Fi disabled: ${report.offlineWifi.wifiDisabled}).$warningSuffix"
            )
        } catch (e: SecurityException) {
            PolicyActionResult.Failure("Policy permission error: ${e.message ?: "security exception"}")
        } catch (e: IllegalStateException) {
            PolicyActionResult.Failure("Lock Task could not start: ${e.message ?: "illegal state"}")
        }
    }

    fun enterMaintenanceMode(
        activity: Activity,
        durationMinutes: Int = DEFAULT_MAINTENANCE_MINUTES
    ): PolicyActionResult {
        if (!isDeviceOwner()) {
            return PolicyActionResult.Failure("Not in managed Device Owner mode.")
        }
        val until = clockMs() + durationMinutes * 60_000L
        prefs.edit()
            .putLong(KEY_MAINTENANCE_UNTIL_MS, until)
            .putInt(KEY_MAINTENANCE_BOOT_COUNT, currentBootCount())
            .apply()
        stopLockTaskIfActive(activity)
        clearLockdownRestrictions()
        return PolicyActionResult.Success(
            "Caregiver maintenance active for $durationMinutes minutes (restrictions lifted; auto-relocks on timeout or reboot)."
        )
    }

    fun isWifiEnabled(): Boolean {
        val state = wifiManager?.wifiState ?: WifiManager.WIFI_STATE_UNKNOWN
        return state == WifiManager.WIFI_STATE_ENABLED || state == WifiManager.WIFI_STATE_ENABLING
    }

    fun setMaintenanceWifiEnabled(enabled: Boolean): PolicyActionResult {
        if (!isDeviceOwner()) {
            return PolicyActionResult.Failure("Device Owner required to toggle Wi-Fi programmatically.")
        }
        val st = status()
        if (st.operatingMode == OperatingMode.MANAGED_LOCKED && enabled) {
            return PolicyActionResult.Failure("Enter Caregiver Maintenance mode before enabling Wi-Fi.")
        }
        safeClearRestriction(ManagedPolicySpec.KEY_DISALLOW_CHANGE_WIFI_STATE)
        safeClearRestriction(UserManager.DISALLOW_CONFIG_WIFI)
        @Suppress("DEPRECATION")
        val accepted = try {
            wifiManager?.setWifiEnabled(enabled) ?: false
        } catch (_: SecurityException) {
            false
        }
        val wifiState = readWifiStateLabel()
        return if (accepted) {
            PolicyActionResult.Success(
                if (enabled) "Wi-Fi enable requested for maintenance ($wifiState)." else "Wi-Fi disable requested ($wifiState)."
            )
        } else {
            PolicyActionResult.Failure("Android rejected Wi-Fi toggle request (current state: $wifiState).")
        }
    }

    fun disableManagedLockTask(activity: Activity): PolicyActionResult {
        prefs.edit()
            .putBoolean(KEY_LOCK_TASK_ENABLED, false)
            .putLong(KEY_MAINTENANCE_UNTIL_MS, 0L)
            .putInt(KEY_MAINTENANCE_BOOT_COUNT, -1)
            .apply()
        stopLockTaskIfActive(activity)
        if (isDeviceOwner()) {
            clearLockdownRestrictions()
            setLiveCaptionPackagesHidden(false)
            try {
                dpm.setLockTaskPackages(adminComponent, emptyArray())
            } catch (e: SecurityException) {
                return PolicyActionResult.Failure("Stopped Lock Task, but failed to clear allowlist: ${e.message}")
            }
        }
        return PolicyActionResult.Success("Managed lockdown disabled, restrictions cleared, and Lock Task allowlist cleared.")
    }

    fun reconcileOnResume(activity: Activity): PolicyActionResult? {
        val action = LockTaskRules.reconcileAction(
            isDeviceOwner = isDeviceOwner(),
            hasPinConfigured = authStore.isPinConfigured(),
            policy = readPersistedPolicy(),
            runtimeLockState = runtimeLockState(),
            nowWallMs = clockMs(),
            currentBootCount = currentBootCount()
        )
        return when (action) {
            ReconcileAction.NO_ACTION -> null
            ReconcileAction.CLEAR_EXPIRED_MAINTENANCE_AND_RELOCK,
            ReconcileAction.ENGAGE_LOCK_TASK -> enableManagedLockTask(activity)
        }
    }

    fun verifyPolicyState(): PolicyVerificationReport {
        val st = status()
        val owner = st.isDeviceOwner
        val enforceOffline = st.offlineWifiEnforced
        val expectedKeys = ManagedPolicySpec.expectedRestrictions(
            sdkInt = Build.VERSION.SDK_INT,
            enforceOfflineWifi = enforceOffline,
            restrictDebugging = st.restrictDebuggingPreference
        )
        val activeBundle: Bundle = if (owner) {
            try {
                dpm.getUserRestrictions(adminComponent)
            } catch (_: Exception) {
                Bundle.EMPTY
            }
        } else {
            Bundle.EMPTY
        }

        val checks = expectedKeys.map { key ->
            val inDpm = activeBundle.getBoolean(key, false)
            val inUm = try {
                userManager.hasUserRestriction(key)
            } catch (_: Exception) {
                false
            }
            RestrictionCheck(
                key = key,
                applied = inDpm,
                verified = inDpm || inUm,
                note = if (!inDpm && !inUm && st.operatingMode == OperatingMode.MANAGED_LOCKED) {
                    "not reported active"
                } else null
            )
        }

        val uninstallBlocked = if (owner) {
            try {
                dpm.isUninstallBlocked(adminComponent, appContext.packageName)
            } catch (_: Exception) {
                false
            }
        } else {
            false
        }

        val wifiStateInt = wifiManager?.wifiState ?: WifiManager.WIFI_STATE_UNKNOWN
        val wifiDisabled = wifiStateInt == WifiManager.WIFI_STATE_DISABLED ||
            wifiStateInt == WifiManager.WIFI_STATE_DISABLING
        val wifiLabel = readWifiStateLabel()
        val apiSupportsChangeWifi = Build.VERSION.SDK_INT >= 33
        val changeWifiRestricted = activeBundle.getBoolean(ManagedPolicySpec.KEY_DISALLOW_CHANGE_WIFI_STATE, false)
        val configWifiRestricted = activeBundle.getBoolean(UserManager.DISALLOW_CONFIG_WIFI, false)
        val wifiNote = when {
            !owner -> "Not Device Owner; cannot enforce Wi-Fi shutdown."
            !apiSupportsChangeWifi -> "Android 10–12 lacks DISALLOW_CHANGE_WIFI_STATE; relies on Lock Task + DISALLOW_CONFIG_WIFI + setWifiEnabled(false)."
            else -> ""
        }
        val offlineWifiStatus = OfflineWifiStatus(
            wifiDisabled = wifiDisabled,
            wifiStateLabel = wifiLabel,
            changeWifiRestricted = changeWifiRestricted,
            configWifiRestricted = configWifiRestricted,
            apiSupportsChangeWifiRestriction = apiSupportsChangeWifi,
            note = wifiNote
        )

        val lockTaskLocked = st.runtimeLockState == RuntimeLockState.LOCKED
        val (level, warnings) = ManagedPolicySpec.evaluateVerificationLevel(
            isDeviceOwner = owner,
            operatingMode = st.operatingMode,
            lockTaskLocked = lockTaskLocked,
            uninstallBlocked = uninstallBlocked,
            restrictions = checks,
            offlineWifi = offlineWifiStatus,
            enforceOfflineWifi = enforceOffline
        )

        return PolicyVerificationReport(
            level = level,
            operatingMode = st.operatingMode,
            lockTaskLocked = lockTaskLocked,
            uninstallBlocked = uninstallBlocked,
            statusBarDisabled = prefs.getBoolean(KEY_STATUS_BAR_DISABLED, false),
            restrictions = checks,
            offlineWifi = offlineWifiStatus,
            warnings = warnings
        )
    }

    fun diagnosticsSummary(): String {
        val st = status()
        val report = verifyPolicyState()
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)
        val totalMiB = memInfo.totalMem / (1024L * 1024L)
        val availMiB = memInfo.availMem / (1024L * 1024L)
        val dm = appContext.resources.displayMetrics
        return buildString {
            appendLine(report.formatSummary())
            appendLine("Device Owner: ${st.isDeviceOwner}")
            appendLine("Lock Task Permitted: ${st.isLockTaskPermitted}")
            appendLine("Runtime Lock State: ${st.runtimeLockState}")
            if (st.maintenanceRemainingMinutes > 0L) {
                appendLine("Maintenance Remaining: ${st.maintenanceRemainingMinutes} min")
            }
            appendLine("Android API: ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
            appendLine("RAM: ${availMiB} MiB free / ${totalMiB} MiB total")
            appendLine("Display: ${dm.widthPixels}x${dm.heightPixels} @ ${dm.densityDpi} dpi")
            append("Boot Count: ${currentBootCount()}")
        }
    }

    private fun disableWifiAsDeviceOwner(): Boolean {
        @Suppress("DEPRECATION")
        return try {
            wifiManager?.setWifiEnabled(false) ?: false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun clearLockdownRestrictions() {
        if (!isDeviceOwner()) return
        for (key in ManagedPolicySpec.allManagedRestrictions(Build.VERSION.SDK_INT)) {
            safeClearRestriction(key)
        }
        try {
            dpm.setStatusBarDisabled(adminComponent, false)
        } catch (_: SecurityException) {
        }
        prefs.edit().putBoolean(KEY_STATUS_BAR_DISABLED, false).apply()
        try {
            dpm.setUninstallBlocked(adminComponent, appContext.packageName, false)
        } catch (_: SecurityException) {
        }
        try {
            dpm.clearPackagePersistentPreferredActivities(adminComponent, appContext.packageName)
        } catch (_: SecurityException) {
        }
    }

    private fun setLiveCaptionPackagesHidden(hidden: Boolean) {
        if (!isDeviceOwner()) return
        for (pkg in ManagedPolicySpec.liveCaptionPackages) {
            try {
                dpm.setApplicationHidden(adminComponent, pkg, hidden)
            } catch (_: Exception) {
                // Best-effort; package may not exist on all Android firmware.
            }
        }
    }

    private fun safeClearRestriction(key: String) {
        try {
            dpm.clearUserRestriction(adminComponent, key)
        } catch (_: Exception) {
        }
    }

    private fun readWifiStateLabel(): String = when (wifiManager?.wifiState) {
        WifiManager.WIFI_STATE_DISABLED -> "DISABLED"
        WifiManager.WIFI_STATE_DISABLING -> "DISABLING"
        WifiManager.WIFI_STATE_ENABLED -> "ENABLED"
        WifiManager.WIFI_STATE_ENABLING -> "ENABLING"
        else -> "UNKNOWN"
    }

    private fun stopLockTaskIfActive(activity: Activity) {
        if (runtimeLockState() != RuntimeLockState.NONE) {
            try {
                activity.stopLockTask()
            } catch (_: IllegalStateException) {
                // Already not in lock task mode.
            }
        }
    }

    companion object {
        const val DEFAULT_MAINTENANCE_MINUTES = 15
        private const val PREFS_NAME = "policy_state"
        private const val KEY_LOCK_TASK_ENABLED = "lock_task_enabled"
        private const val KEY_MAINTENANCE_UNTIL_MS = "maintenance_until_wall_ms"
        private const val KEY_MAINTENANCE_BOOT_COUNT = "maintenance_boot_count"
        private const val KEY_OFFLINE_WIFI_ENFORCED = "offline_wifi_enforced"
        private const val KEY_RESTRICT_DEBUGGING = "restrict_debugging"
        private const val KEY_STATUS_BAR_DISABLED = "status_bar_disabled"
    }
}
