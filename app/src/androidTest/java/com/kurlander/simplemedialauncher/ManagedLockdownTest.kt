package com.kurlander.simplemedialauncher

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.UserManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kurlander.simplemedialauncher.policy.LockTaskController
import com.kurlander.simplemedialauncher.policy.ManagedPolicySpec
import com.kurlander.simplemedialauncher.policy.PolicyActionResult
import com.kurlander.simplemedialauncher.policy.VerificationLevel
import com.kurlander.simplemedialauncher.security.CaregiverAuthStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M2 instrumentation verification of non-exported activity hardening, Device Owner UserManager
 * restrictions, uninstall blocking, offline Wi-Fi shutdown, maintenance lifting, and relock.
 */
@RunWith(AndroidJUnit4::class)
class ManagedLockdownTest {
    private lateinit var context: Context

    @Before @After fun prepareState() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("caregiver_auth", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("policy_state", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun internalActivitiesAreStrictlyNonExported() {
        val pm = context.packageManager
        val protectedActivities = listOf(
            CaregiverAdminActivity::class.java,
            MediaLibraryActivity::class.java,
            VideoPlayerActivity::class.java,
            PhotoViewerActivity::class.java
        )
        for (cls in protectedActivities) {
            val info = pm.getActivityInfo(ComponentName(context, cls), 0)
            assertFalse("${cls.simpleName} must not be exported", info.exported)
        }
    }

    @Test fun stagedLockdownAppliesVerifiedRestrictionsAndOfflineWifiAndReversesCleanly() {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val am = context.getSystemService(ActivityManager::class.java)
        val wifi = context.getSystemService(WifiManager::class.java)
        val admin = ComponentName(context, LauncherAdminReceiver::class.java)

        assumeTrue("Requires Device Owner on disposable test AVD", dpm.isDeviceOwnerApp(context.packageName))

        val authStore = CaregiverAuthStore(context)
        val controller = LockTaskController(context, authStore)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                // Guardrail: enabling lockdown without a configured caregiver PIN must fail.
                scenario.onActivity { activity ->
                    val blocked = controller.enableManagedLockTask(activity)
                    assertTrue("Expected guardrail failure before PIN setup", blocked is PolicyActionResult.Failure)
                }

                // Configure caregiver PIN and enable full managed lockdown.
                authStore.configurePinAndGenerateRecovery("739150")
                scenario.onActivity { activity ->
                    val enabled = controller.enableManagedLockTask(activity)
                    assertTrue("Expected managed lockdown success: $enabled", enabled is PolicyActionResult.Success)
                }

                waitUntil { am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_LOCKED }
                assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, am.lockTaskModeState)
                assertTrue(dpm.isUninstallBlocked(admin, context.packageName))

                // Verify all expected UserManager restrictions are active, and SD mount / debugging are NOT blocked.
                val activeRestrictions = dpm.getUserRestrictions(admin)
                val expected = ManagedPolicySpec.expectedRestrictions(
                    sdkInt = Build.VERSION.SDK_INT,
                    enforceOfflineWifi = true,
                    restrictDebugging = false
                )
                for (key in expected) {
                    assertTrue("Expected restriction active: $key", activeRestrictions.getBoolean(key, false))
                }
                assertFalse(
                    "Portable SD mount must never be blocked",
                    activeRestrictions.getBoolean(UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA, false)
                )
                assertFalse(
                    "Debugging must never be blocked in DEBUG builds",
                    activeRestrictions.getBoolean(UserManager.DISALLOW_DEBUGGING_FEATURES, false)
                )

                // Verify offline Wi-Fi shutdown actually took effect.
                waitUntil {
                    val state = wifi.wifiState
                    state == WifiManager.WIFI_STATE_DISABLED || state == WifiManager.WIFI_STATE_DISABLING
                }
                val report = controller.verifyPolicyState()
                assertTrue("Expected Wi-Fi disabled in report: ${report.formatSummary()}", report.offlineWifi.wifiDisabled)
                assertEquals(report.formatSummary(), VerificationLevel.FULLY_VERIFIED, report.level)

                // Enter caregiver maintenance mode -> Lock Task stops and all lockdown restrictions are lifted.
                scenario.onActivity { activity ->
                    val maint = controller.enterMaintenanceMode(activity, durationMinutes = 15)
                    assertTrue(maint is PolicyActionResult.Success)
                }
                waitUntil { am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_NONE }
                val maintRestrictions = dpm.getUserRestrictions(admin)
                for (key in expected) {
                    assertFalse("Expected restriction lifted in maintenance: $key", maintRestrictions.getBoolean(key, false))
                }
                assertFalse(dpm.isUninstallBlocked(admin, context.packageName))
                assertEquals(VerificationLevel.MAINTENANCE_ACTIVE, controller.verifyPolicyState().level)

                // Relock now -> re-engages Lock Task, restrictions, and offline Wi-Fi.
                scenario.onActivity { activity ->
                    val relocked = controller.enableManagedLockTask(activity)
                    assertTrue(relocked is PolicyActionResult.Success)
                }
                waitUntil { am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_LOCKED }
                assertTrue(dpm.isUninstallBlocked(admin, context.packageName))
            } finally {
                // Always leave the disposable AVD cleanly unlocked and unrestricted.
                scenario.onActivity { activity ->
                    controller.disableManagedLockTask(activity)
                }
                waitUntil { am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_NONE }
            }
        }
    }

    private fun waitUntil(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(150)
        }
    }
}
