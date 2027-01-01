package com.kurlander.dirtsimplemedia.policy

import android.os.UserManager

enum class OrientationPreference {
    AUTO,
    LANDSCAPE,
    PORTRAIT
}

enum class ResumeTimeoutOption(val hours: Int) {
    OFF(0),
    HOURS_4(4),
    HOURS_12(12),
    HOURS_24(24),
    HOURS_48(48),
    ALWAYS(-1);

    fun maxAgeMs(): Long = when {
        hours == 0 -> 0L
        hours < 0 -> -1L
        else -> hours * 3_600_000L
    }

    companion object {
        val DEFAULT = HOURS_12

        fun fromHours(hours: Int): ResumeTimeoutOption? =
            entries.firstOrNull { it.hours == hours }
    }
}

enum class PictureCaptionMode {
    NONE,
    TITLE,
    DATE;

    companion object {
        val DEFAULT = NONE
    }
}

enum class FolderMode {
    VIDEO,
    GALLERY,
    CHOICE
}

enum class FolderSortOrder {
    NAME,
    NEWEST,
    OLDEST;

    companion object {
        val DEFAULT = NAME
    }
}

enum class SpeakMode {
    NONE,
    ITEMS,
    ALL;

    companion object {
        val DEFAULT = NONE
    }
}

enum class VerificationLevel {
    FULLY_VERIFIED,
    PARTIAL_WITH_WARNINGS,
    MAINTENANCE_ACTIVE,
    UNLOCKED_MANAGED,
    BASIC_UNMANAGED
}

data class RestrictionCheck(
    val key: String,
    val applied: Boolean,
    val verified: Boolean,
    val note: String? = null
)

data class OfflineWifiStatus(
    val wifiDisabled: Boolean,
    val wifiStateLabel: String,
    val changeWifiRestricted: Boolean,
    val configWifiRestricted: Boolean,
    val apiSupportsChangeWifiRestriction: Boolean,
    val note: String
)

data class PolicyVerificationReport(
    val level: VerificationLevel,
    val operatingMode: OperatingMode,
    val lockTaskLocked: Boolean,
    val uninstallBlocked: Boolean,
    val statusBarDisabled: Boolean,
    val restrictions: List<RestrictionCheck>,
    val offlineWifi: OfflineWifiStatus,
    val warnings: List<String>
) {
    fun formatSummary(): String = buildString {
        appendLine("Verification: $level")
        appendLine("Operating Mode: $operatingMode")
        appendLine("Lock Task Active (LOCKED): $lockTaskLocked")
        appendLine("Uninstall Blocked: $uninstallBlocked")
        appendLine("Status Bar Disabled: $statusBarDisabled")
        appendLine("Wi-Fi Disabled: ${offlineWifi.wifiDisabled} (${offlineWifi.wifiStateLabel})")
        appendLine("Wi-Fi Config Blocked: ${offlineWifi.configWifiRestricted}")
        appendLine(
            "Wi-Fi Toggle Blocked (API 33+): ${offlineWifi.changeWifiRestricted}" +
                if (!offlineWifi.apiSupportsChangeWifiRestriction) " (N/A on API < 33)" else ""
        )
        val okCount = restrictions.count { it.verified }
        appendLine("User Restrictions Verified: $okCount/${restrictions.size}")
        if (offlineWifi.note.isNotEmpty()) {
            appendLine("Wi-Fi Note: ${offlineWifi.note}")
        }
        if (warnings.isNotEmpty()) {
            appendLine("Warnings:")
            warnings.forEach { appendLine("  - $it") }
        }
    }.trimEnd()
}

/**
 * Pure JVM specification of Device Owner restrictions and validation rules per Android API level.
 * Never includes DISALLOW_MOUNT_PHYSICAL_MEDIA (portable microSD is required for playback).
 * Never includes DISALLOW_DEBUGGING_FEATURES unless explicitly opted in on non-debug/authorized units.
 */
object ManagedPolicySpec {
    /** Baseline restrictions applied during Managed Locked mode across API 29+. */
    val baseLockdownRestrictions: List<String> = listOf(
        UserManager.DISALLOW_UNINSTALL_APPS,
        UserManager.DISALLOW_INSTALL_APPS,
        UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
        UserManager.DISALLOW_MODIFY_ACCOUNTS,
        UserManager.DISALLOW_CONFIG_WIFI,
        UserManager.DISALLOW_SAFE_BOOT,
        UserManager.DISALLOW_FACTORY_RESET,
        UserManager.DISALLOW_CREATE_WINDOWS
    )

    /** Constant value of UserManager.DISALLOW_CHANGE_WIFI_STATE (added in Android 13 / API 33). */
    const val KEY_DISALLOW_CHANGE_WIFI_STATE = "no_change_wifi_state"

    /**
     * Optional system overlay packages (e.g., Android System Intelligence / Live Caption)
     * hidden during Managed Lockdown so volume-panel shortcuts cannot enable floating captions
     * over media playback. Cleanly unhidden if Managed Lockdown is disabled.
     */
    val liveCaptionPackages: List<String> = listOf(
        "com.google.android.as"
    )

    /** Restrictions we explicitly forbid applying because they break core launcher functionality. */
    val forbiddenRestrictions: Set<String> = setOf(
        UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA
    )

    fun expectedRestrictions(
        sdkInt: Int,
        enforceOfflineWifi: Boolean = true,
        restrictDebugging: Boolean = false
    ): List<String> {
        val list = mutableListOf<String>()
        list.addAll(baseLockdownRestrictions)
        if (enforceOfflineWifi && sdkInt >= 33) {
            list.add(KEY_DISALLOW_CHANGE_WIFI_STATE)
        }
        if (restrictDebugging) {
            list.add(UserManager.DISALLOW_DEBUGGING_FEATURES)
        }
        return list.filterNot { it in forbiddenRestrictions }.distinct()
    }

    /** Full list of restrictions managed by this app so maintenance/disable can clear all of them cleanly. */
    fun allManagedRestrictions(sdkInt: Int): List<String> =
        expectedRestrictions(sdkInt = sdkInt, enforceOfflineWifi = true, restrictDebugging = true)

    fun evaluateVerificationLevel(
        isDeviceOwner: Boolean,
        operatingMode: OperatingMode,
        lockTaskLocked: Boolean,
        uninstallBlocked: Boolean,
        restrictions: List<RestrictionCheck>,
        offlineWifi: OfflineWifiStatus,
        enforceOfflineWifi: Boolean
    ): Pair<VerificationLevel, List<String>> {
        if (!isDeviceOwner) {
            return VerificationLevel.BASIC_UNMANAGED to listOf(
                "App is not Device Owner. Basic launcher mode cannot prevent system escapes."
            )
        }
        if (operatingMode == OperatingMode.CAREGIVER_MAINTENANCE) {
            return VerificationLevel.MAINTENANCE_ACTIVE to listOf(
                "Caregiver maintenance mode is active; lockdown restrictions are temporarily lifted."
            )
        }
        if (operatingMode == OperatingMode.MANAGED_UNLOCKED && !lockTaskLocked) {
            return VerificationLevel.UNLOCKED_MANAGED to emptyList()
        }

        val warnings = mutableListOf<String>()
        if (!lockTaskLocked) {
            warnings.add("ActivityManager reports Lock Task is not currently LOCKED.")
        }
        if (!uninstallBlocked) {
            warnings.add("Package uninstall block did not verify.")
        }
        restrictions.filter { !it.verified }.forEach { check ->
            warnings.add("Restriction not active: ${check.key}${check.note?.let { " ($it)" } ?: ""}")
        }
        if (enforceOfflineWifi) {
            if (!offlineWifi.wifiDisabled) {
                warnings.add("Wi-Fi is still enabled (${offlineWifi.wifiStateLabel}).")
            }
            if (!offlineWifi.configWifiRestricted) {
                warnings.add("Wi-Fi configuration restriction is not active.")
            }
            if (offlineWifi.apiSupportsChangeWifiRestriction && !offlineWifi.changeWifiRestricted) {
                warnings.add("Android 13+ Wi-Fi toggle restriction is not active.")
            }
        }
        val level = if (warnings.isEmpty()) {
            VerificationLevel.FULLY_VERIFIED
        } else {
            VerificationLevel.PARTIAL_WITH_WARNINGS
        }
        return level to warnings
    }
}
