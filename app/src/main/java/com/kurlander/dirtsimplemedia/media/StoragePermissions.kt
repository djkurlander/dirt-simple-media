package com.kurlander.dirtsimplemedia.media

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.kurlander.dirtsimplemedia.Collection
import com.kurlander.dirtsimplemedia.LauncherAdminReceiver
import com.kurlander.dirtsimplemedia.policy.FolderMode

/**
 * Versioned runtime media permission helper (API 29-32 vs API 33+ vs API 34+ partial access).
 */
object StoragePermissions {
    fun requiredPermissionsFor(mode: FolderMode): Array<String> = when {
        Build.VERSION.SDK_INT >= 33 -> when (mode) {
            FolderMode.VIDEO -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
            FolderMode.GALLERY -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO
            )
            FolderMode.CHOICE -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        }
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun hasFullAccessFor(context: Context, mode: FolderMode): Boolean =
        requiredPermissionsFor(mode).all { perm ->
            context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
        }

    fun hasAnyAccessFor(context: Context, mode: FolderMode): Boolean {
        if (hasFullAccessFor(context, mode)) return true
        if (Build.VERSION.SDK_INT >= 33 && mode == FolderMode.GALLERY) {
            if (requiredPermissionsFor(mode).any { perm ->
                    context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
                }) {
                return true
            }
        }
        if (Build.VERSION.SDK_INT >= 34 && mode != FolderMode.VIDEO) {
            return context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
                PackageManager.PERMISSION_GRANTED
        }
        return false
    }

    fun isPartialAccessOnly(context: Context, mode: FolderMode): Boolean =
        !hasFullAccessFor(context, mode) && hasAnyAccessFor(context, mode)

    fun requiredPermissionsFor(collection: Collection): Array<String> = when {
        Build.VERSION.SDK_INT >= 33 -> when (collection) {
            Collection.MOVIES, Collection.YOUTUBE -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
            Collection.PICTURES -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO
            )
        }
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun allRequiredMediaPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 33) {
        arrayOf(
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_AUDIO
        )
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun hasFullAccessFor(context: Context, collection: Collection): Boolean =
        requiredPermissionsFor(collection).all { perm ->
            context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
        }

    fun hasAnyAccessFor(context: Context, collection: Collection): Boolean {
        if (hasFullAccessFor(context, collection)) return true
        if (Build.VERSION.SDK_INT >= 33 && collection == Collection.PICTURES) {
            if (requiredPermissionsFor(collection).any { perm ->
                    context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
                }) {
                return true
            }
        }
        if (Build.VERSION.SDK_INT >= 34) {
            return context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
                PackageManager.PERMISSION_GRANTED
        }
        return false
    }

    fun isPartialAccessOnly(context: Context, collection: Collection): Boolean =
        !hasFullAccessFor(context, collection) && hasAnyAccessFor(context, collection)

    /**
     * When Device Owner, attempts to grant read-only media permissions without breaking if OEM blocks it.
     */
    fun tryAutoGrantAsDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        val admin = ComponentName(context, LauncherAdminReceiver::class.java)
        var allGranted = true
        for (perm in allRequiredMediaPermissions()) {
            val ok = try {
                dpm.setPermissionGrantState(
                    admin,
                    context.packageName,
                    perm,
                    DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
                )
            } catch (_: SecurityException) {
                false
            }
            if (!ok) allGranted = false
        }
        return allGranted
    }
}
