package org.example.simplemedialauncher.policy

import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.provider.Settings
import org.example.simplemedialauncher.LauncherAdminReceiver
import org.example.simplemedialauncher.MainActivity
import org.example.simplemedialauncher.security.CaregiverAuthStore

data class PolicyStatus(
    val operatingMode: OperatingMode,
    val isDeviceOwner: Boolean,
    val hasPinConfigured: Boolean,
    val lockTaskEnabledPreference: Boolean,
    val isLockTaskPermitted: Boolean,
    val runtimeLockState: RuntimeLockState,
    val maintenanceRemainingMinutes: Long
)

sealed class PolicyActionResult {
    data class Success(val detail: String) : PolicyActionResult()
    data class Failure(val reason: String) : PolicyActionResult()
}

/**
 * Manages reversible Device Owner Lock Task mode, persistent Home binding, and timed maintenance.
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
            maintenanceRemainingMinutes = remMin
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

            prefs.edit()
                .putBoolean(KEY_LOCK_TASK_ENABLED, true)
                .putLong(KEY_MAINTENANCE_UNTIL_MS, 0L)
                .putInt(KEY_MAINTENANCE_BOOT_COUNT, -1)
                .apply()

            activity.startLockTask()
            val actual = runtimeLockState()
            if (actual == RuntimeLockState.PINNED) {
                activity.stopLockTask()
                return PolicyActionResult.Failure("Device entered user-exitable screen pinning instead of managed Lock Task.")
            }
            PolicyActionResult.Success("Managed Lock Task requested (state: $actual).")
        } catch (e: SecurityException) {
            PolicyActionResult.Failure("Policy permission error: ${e.message ?: "security exception"}")
        } catch (e: IllegalStateException) {
            PolicyActionResult.Failure("Lock Task could not start: ${e.message ?: "illegal state"}")
        }
    }

    fun enterMaintenanceMode(activity: Activity, durationMinutes: Int = DEFAULT_MAINTENANCE_MINUTES): PolicyActionResult {
        if (!isDeviceOwner()) {
            return PolicyActionResult.Failure("Not in managed Device Owner mode.")
        }
        val until = clockMs() + durationMinutes * 60_000L
        prefs.edit()
            .putLong(KEY_MAINTENANCE_UNTIL_MS, until)
            .putInt(KEY_MAINTENANCE_BOOT_COUNT, currentBootCount())
            .apply()
        stopLockTaskIfActive(activity)
        return PolicyActionResult.Success(
            "Caregiver maintenance active for $durationMinutes minutes (auto-relocks on timeout or reboot)."
        )
    }

    fun disableManagedLockTask(activity: Activity): PolicyActionResult {
        prefs.edit()
            .putBoolean(KEY_LOCK_TASK_ENABLED, false)
            .putLong(KEY_MAINTENANCE_UNTIL_MS, 0L)
            .putInt(KEY_MAINTENANCE_BOOT_COUNT, -1)
            .apply()
        stopLockTaskIfActive(activity)
        if (isDeviceOwner()) {
            try {
                dpm.setLockTaskPackages(adminComponent, emptyArray())
            } catch (e: SecurityException) {
                return PolicyActionResult.Failure("Stopped Lock Task, but failed to clear allowlist: ${e.message}")
            }
        }
        return PolicyActionResult.Success("Managed Lock Task disabled and Lock Task allowlist cleared.")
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

    fun diagnosticsSummary(): String {
        val st = status()
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)
        val totalMiB = memInfo.totalMem / (1024L * 1024L)
        val availMiB = memInfo.availMem / (1024L * 1024L)
        val dm = appContext.resources.displayMetrics
        return buildString {
            appendLine("Mode: ${st.operatingMode}")
            appendLine("Device Owner: ${st.isDeviceOwner}")
            appendLine("Lock Task Permitted: ${st.isLockTaskPermitted}")
            appendLine("Runtime Lock State: ${st.runtimeLockState}")
            appendLine("Lock Task Enabled Pref: ${st.lockTaskEnabledPreference}")
            if (st.maintenanceRemainingMinutes > 0L) {
                appendLine("Maintenance Remaining: ${st.maintenanceRemainingMinutes} min")
            }
            appendLine("Android API: ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
            appendLine("RAM: ${availMiB} MiB free / ${totalMiB} MiB total")
            appendLine("Display: ${dm.widthPixels}x${dm.heightPixels} @ ${dm.densityDpi} dpi")
            append("Boot Count: ${currentBootCount()}")
        }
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
    }
}
