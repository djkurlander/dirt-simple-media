package com.kurlander.simplemedialauncher.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.kurlander.simplemedialauncher.Collection

/**
 * Stores caregiver-granted Storage Access Framework (SAF) folder tree URIs per collection.
 * Used as a read-only fallback when MediaStore indexing is unavailable or incomplete.
 */
class SafFolderStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveTreeUri(collection: Collection, treeUri: Uri) {
        try {
            appContext.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // Some SAF providers do not support persistable flags; store anyway for current session.
        }
        prefs.edit().putString(key(collection), treeUri.toString()).apply()
    }

    fun getValidTreeUri(collection: Collection): Uri? {
        val raw = prefs.getString(key(collection), null) ?: return null
        val uri = Uri.parse(raw)
        val persisted = appContext.contentResolver.persistedUriPermissions.any { perm ->
            perm.uri == uri && perm.isReadPermission
        }
        if (!persisted) {
            // Grant was revoked or card changed; clear stale entry cleanly.
            clearTreeUri(collection)
            return null
        }
        return uri
    }

    fun clearTreeUri(collection: Collection) {
        prefs.edit().remove(key(collection)).apply()
    }

    private fun key(collection: Collection) = "saf_tree_${collection.name.lowercase()}"

    companion object {
        private const val PREFS_NAME = "saf_folder_grants"
    }
}
