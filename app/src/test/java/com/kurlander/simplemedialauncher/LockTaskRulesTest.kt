package com.kurlander.simplemedialauncher

import com.kurlander.simplemedialauncher.policy.LockTaskRules
import com.kurlander.simplemedialauncher.policy.OperatingMode
import com.kurlander.simplemedialauncher.policy.PersistedPolicy
import com.kurlander.simplemedialauncher.policy.ReconcileAction
import com.kurlander.simplemedialauncher.policy.RuntimeLockState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockTaskRulesTest {
    @Test fun neverEngagesLockTaskWithoutDeviceOwnerOrPin() {
        val enabled = PersistedPolicy(lockTaskEnabled = true)
        assertEquals(
            ReconcileAction.NO_ACTION,
            LockTaskRules.reconcileAction(false, true, enabled, RuntimeLockState.NONE, 1000L, 1)
        )
        assertEquals(
            ReconcileAction.NO_ACTION,
            LockTaskRules.reconcileAction(true, false, enabled, RuntimeLockState.NONE, 1000L, 1)
        )
        assertEquals(
            OperatingMode.BASIC_UNMANAGED,
            LockTaskRules.evaluateOperatingMode(false, true, enabled, RuntimeLockState.PINNED, 1000L, 1)
        )
    }

    @Test fun maintenanceExpiresOnTimeoutAndOnReboot() {
        val policy = PersistedPolicy(
            lockTaskEnabled = true,
            maintenanceUntilWallMs = 100_000L,
            maintenanceBootCount = 3
        )
        assertTrue(LockTaskRules.isMaintenanceActive(policy, 50_000L, 3))
        assertEquals(
            ReconcileAction.NO_ACTION,
            LockTaskRules.reconcileAction(true, true, policy, RuntimeLockState.NONE, 50_000L, 3)
        )
        assertEquals(
            OperatingMode.CAREGIVER_MAINTENANCE,
            LockTaskRules.evaluateOperatingMode(true, true, policy, RuntimeLockState.NONE, 50_000L, 3)
        )

        // Timeout elapsed -> clear maintenance and relock
        assertFalse(LockTaskRules.isMaintenanceActive(policy, 100_000L, 3))
        assertEquals(
            ReconcileAction.CLEAR_EXPIRED_MAINTENANCE_AND_RELOCK,
            LockTaskRules.reconcileAction(true, true, policy, RuntimeLockState.NONE, 100_000L, 3)
        )

        // Device rebooted (bootCount incremented) -> immediately relock even before wall-clock deadline
        assertFalse(LockTaskRules.isMaintenanceActive(policy, 50_000L, 4))
        assertEquals(
            ReconcileAction.CLEAR_EXPIRED_MAINTENANCE_AND_RELOCK,
            LockTaskRules.reconcileAction(true, true, policy, RuntimeLockState.NONE, 50_000L, 4)
        )
    }

    @Test fun pinnedModeDoesNotCountAsManagedLocked() {
        val enabled = PersistedPolicy(lockTaskEnabled = true)
        assertEquals(
            OperatingMode.MANAGED_UNLOCKED,
            LockTaskRules.evaluateOperatingMode(true, true, enabled, RuntimeLockState.PINNED, 1000L, 1)
        )
        assertEquals(
            ReconcileAction.ENGAGE_LOCK_TASK,
            LockTaskRules.reconcileAction(true, true, enabled, RuntimeLockState.PINNED, 1000L, 1)
        )
    }
}
