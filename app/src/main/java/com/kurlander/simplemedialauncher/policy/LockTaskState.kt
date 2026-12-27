package com.kurlander.simplemedialauncher.policy

enum class OperatingMode {
    /** Device Owner active and real managed Lock Task mode is engaged. */
    MANAGED_LOCKED,
    /** Device Owner active, Lock Task configured, caregiver temporarily unlocked. */
    CAREGIVER_MAINTENANCE,
    /** Device Owner active, but Lock Task is not currently enabled or not engaged. */
    MANAGED_UNLOCKED,
    /** App is not Device Owner; strong lockdown is unavailable. */
    BASIC_UNMANAGED
}

enum class RuntimeLockState {
    NONE,
    LOCKED,
    PINNED
}

data class PersistedPolicy(
    val lockTaskEnabled: Boolean = false,
    val maintenanceUntilWallMs: Long = 0L,
    val maintenanceBootCount: Int = -1
)

enum class ReconcileAction {
    NO_ACTION,
    CLEAR_EXPIRED_MAINTENANCE_AND_RELOCK,
    ENGAGE_LOCK_TASK
}

/**
 * Pure policy decision rules so reboot/timeout relock and safety guardrails are unit-tested on JVM.
 */
object LockTaskRules {
    fun isMaintenanceActive(policy: PersistedPolicy, nowWallMs: Long, currentBootCount: Int): Boolean {
        if (policy.maintenanceUntilWallMs <= 0L) return false
        if (currentBootCount >= 0 && policy.maintenanceBootCount >= 0 &&
            currentBootCount != policy.maintenanceBootCount
        ) {
            return false
        }
        return nowWallMs < policy.maintenanceUntilWallMs
    }

    fun maintenanceRemainingMs(policy: PersistedPolicy, nowWallMs: Long, currentBootCount: Int): Long {
        if (!isMaintenanceActive(policy, nowWallMs, currentBootCount)) return 0L
        return (policy.maintenanceUntilWallMs - nowWallMs).coerceAtLeast(0L)
    }

    fun evaluateOperatingMode(
        isDeviceOwner: Boolean,
        hasPinConfigured: Boolean,
        policy: PersistedPolicy,
        runtimeLockState: RuntimeLockState,
        nowWallMs: Long,
        currentBootCount: Int
    ): OperatingMode {
        if (!isDeviceOwner) return OperatingMode.BASIC_UNMANAGED
        if (policy.lockTaskEnabled && hasPinConfigured &&
            isMaintenanceActive(policy, nowWallMs, currentBootCount)
        ) {
            return OperatingMode.CAREGIVER_MAINTENANCE
        }
        if (runtimeLockState == RuntimeLockState.LOCKED) {
            return OperatingMode.MANAGED_LOCKED
        }
        return OperatingMode.MANAGED_UNLOCKED
    }

    fun reconcileAction(
        isDeviceOwner: Boolean,
        hasPinConfigured: Boolean,
        policy: PersistedPolicy,
        runtimeLockState: RuntimeLockState,
        nowWallMs: Long,
        currentBootCount: Int
    ): ReconcileAction {
        // Never engage restrictive policies without Device Owner and a configured caregiver PIN.
        if (!isDeviceOwner || !hasPinConfigured || !policy.lockTaskEnabled) {
            return ReconcileAction.NO_ACTION
        }
        if (policy.maintenanceUntilWallMs > 0L) {
            return if (isMaintenanceActive(policy, nowWallMs, currentBootCount)) {
                ReconcileAction.NO_ACTION
            } else {
                ReconcileAction.CLEAR_EXPIRED_MAINTENANCE_AND_RELOCK
            }
        }
        return if (runtimeLockState == RuntimeLockState.LOCKED) {
            ReconcileAction.NO_ACTION
        } else {
            ReconcileAction.ENGAGE_LOCK_TASK
        }
    }
}
