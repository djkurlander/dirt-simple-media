package com.kurlander.simplemedialauncher

import android.os.UserManager
import com.kurlander.simplemedialauncher.policy.DeviceComfortPrefs
import com.kurlander.simplemedialauncher.policy.ManagedPolicySpec
import com.kurlander.simplemedialauncher.policy.OfflineWifiStatus
import com.kurlander.simplemedialauncher.policy.OperatingMode
import com.kurlander.simplemedialauncher.policy.RestrictionCheck
import com.kurlander.simplemedialauncher.policy.VerificationLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedPolicySpecTest {
    @Test fun expectedRestrictionsRespectApiLevelAndNeverBlockSdMountOrDefaultDebugging() {
        val api31 = ManagedPolicySpec.expectedRestrictions(sdkInt = 31, enforceOfflineWifi = true, restrictDebugging = false)
        assertTrue(UserManager.DISALLOW_CONFIG_WIFI in api31)
        assertTrue(UserManager.DISALLOW_UNINSTALL_APPS in api31)
        assertTrue(UserManager.DISALLOW_CREATE_WINDOWS in api31)
        assertFalse(ManagedPolicySpec.KEY_DISALLOW_CHANGE_WIFI_STATE in api31)
        assertFalse(UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA in api31)
        assertFalse(UserManager.DISALLOW_DEBUGGING_FEATURES in api31)

        val api35 = ManagedPolicySpec.expectedRestrictions(sdkInt = 35, enforceOfflineWifi = true, restrictDebugging = false)
        assertTrue(ManagedPolicySpec.KEY_DISALLOW_CHANGE_WIFI_STATE in api35)
        assertFalse(UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA in api35)
        assertFalse(UserManager.DISALLOW_DEBUGGING_FEATURES in api35)

        val optInDebug = ManagedPolicySpec.expectedRestrictions(sdkInt = 35, enforceOfflineWifi = true, restrictDebugging = true)
        assertTrue(UserManager.DISALLOW_DEBUGGING_FEATURES in optInDebug)
    }

    @Test fun verificationReportDetectsFullPartialMaintenanceAndBasicModes() {
        val allVerified = listOf(
            RestrictionCheck(UserManager.DISALLOW_CONFIG_WIFI, applied = true, verified = true),
            RestrictionCheck(ManagedPolicySpec.KEY_DISALLOW_CHANGE_WIFI_STATE, applied = true, verified = true)
        )
        val offlineOk = OfflineWifiStatus(
            wifiDisabled = true,
            wifiStateLabel = "DISABLED",
            changeWifiRestricted = true,
            configWifiRestricted = true,
            apiSupportsChangeWifiRestriction = true,
            note = ""
        )

        val (fullLevel, fullWarnings) = ManagedPolicySpec.evaluateVerificationLevel(
            isDeviceOwner = true,
            operatingMode = OperatingMode.MANAGED_LOCKED,
            lockTaskLocked = true,
            uninstallBlocked = true,
            restrictions = allVerified,
            offlineWifi = offlineOk,
            enforceOfflineWifi = true
        )
        assertEquals(VerificationLevel.FULLY_VERIFIED, fullLevel)
        assertTrue(fullWarnings.isEmpty())

        // If Wi-Fi is still enabled, never claim FULLY_VERIFIED
        val wifiStillOn = offlineOk.copy(wifiDisabled = false, wifiStateLabel = "ENABLED")
        val (partialLevel, partialWarnings) = ManagedPolicySpec.evaluateVerificationLevel(
            isDeviceOwner = true,
            operatingMode = OperatingMode.MANAGED_LOCKED,
            lockTaskLocked = true,
            uninstallBlocked = true,
            restrictions = allVerified,
            offlineWifi = wifiStillOn,
            enforceOfflineWifi = true
        )
        assertEquals(VerificationLevel.PARTIAL_WITH_WARNINGS, partialLevel)
        assertTrue(partialWarnings.any { it.contains("Wi-Fi is still enabled") })

        // Unmanaged basic mode must never report verified lockdown
        val (basicLevel, _) = ManagedPolicySpec.evaluateVerificationLevel(
            isDeviceOwner = false,
            operatingMode = OperatingMode.BASIC_UNMANAGED,
            lockTaskLocked = false,
            uninstallBlocked = false,
            restrictions = emptyList(),
            offlineWifi = offlineOk,
            enforceOfflineWifi = true
        )
        assertEquals(VerificationLevel.BASIC_UNMANAGED, basicLevel)
    }

    @Test fun comfortVolumeCapBoundsAreSanitized() {
        assertEquals(10, DeviceComfortPrefs.sanitizeVolumePercent(0))
        assertEquals(100, DeviceComfortPrefs.sanitizeVolumePercent(150))
        assertEquals(7, DeviceComfortPrefs.computeMaxStreamIndex(15, 50))
        assertEquals(15, DeviceComfortPrefs.computeMaxStreamIndex(15, 100))
    }
}
