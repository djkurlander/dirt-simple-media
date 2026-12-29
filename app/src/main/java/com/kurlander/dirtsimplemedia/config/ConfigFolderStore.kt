package com.kurlander.dirtsimplemedia.config

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.kurlander.dirtsimplemedia.policy.DeviceComfortPrefs
import java.security.MessageDigest

sealed class ConfigSyncResult {
    data object NotLinked : ConfigSyncResult()
    data object NotFound : ConfigSyncResult()
    data object Unchanged : ConfigSyncResult()
    data class Applied(val config: PortableConfig, val fileName: String) : ConfigSyncResult()
    data class Rejected(val reason: String) : ConfigSyncResult()
    data class ReadError(val detail: String) : ConfigSyncResult()
}

/**
 * Persists a caregiver-granted Storage Access Framework (SAF) folder URI (such as
 * _DirtSimpleMedia/ or Settings/) and automatically reads, validates, and applies
 * config.json on app startup and microSD card mount whenever the file's SHA-256 changes.
 *
 * Strictly read-only, capped to 16 KiB, and never accepts secrets or security-policy fields.
 */
class ConfigFolderStore(
    context: Context,
    private val comfortPrefs: DeviceComfortPrefs = DeviceComfortPrefs(context)
) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveTreeUri(treeUri: Uri) {
        try {
            resolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // Some providers omit persistable flags; keep URI for current session.
        }
        prefs.edit()
            .putString(KEY_TREE_URI, treeUri.toString())
            .remove(KEY_LAST_HASH)
            .apply()
    }

    fun getValidTreeUri(): Uri? {
        val raw = prefs.getString(KEY_TREE_URI, null) ?: return null
        val uri = Uri.parse(raw)
        val persisted = resolver.persistedUriPermissions.any { perm ->
            perm.uri == uri && perm.isReadPermission
        }
        if (!persisted) {
            clearTreeUri()
            return null
        }
        return uri
    }

    fun isLinked(): Boolean = getValidTreeUri() != null

    fun clearTreeUri() {
        prefs.edit()
            .remove(KEY_TREE_URI)
            .remove(KEY_LAST_HASH)
            .remove(KEY_LAST_STATUS)
            .apply()
    }

    fun lastSyncStatus(): String = prefs.getString(KEY_LAST_STATUS, "").orEmpty()

    /**
     * Checks the linked config folder for config.json and applies it if its contents changed
     * (or if [force] is true). Safe to call on a background thread on startup and SD mount.
     */
    fun syncIfChanged(force: Boolean = false): ConfigSyncResult {
        val treeUri = getValidTreeUri() ?: return ConfigSyncResult.NotLinked
        val configDocUri = try {
            findConfigDocumentUri(treeUri)
        } catch (e: Exception) {
            val status = "Card unavailable (${e.javaClass.simpleName})"
            recordStatus(status)
            return ConfigSyncResult.ReadError(status)
        } ?: run {
            recordStatus("No config.json found in linked folder")
            return ConfigSyncResult.NotFound
        }

        val bytes = try {
            readBoundedBytes(configDocUri)
        } catch (e: Exception) {
            val status = "Could not read config.json (${e.javaClass.simpleName})"
            recordStatus(status)
            return ConfigSyncResult.ReadError(status)
        } ?: run {
            val status = "Could not open config.json"
            recordStatus(status)
            return ConfigSyncResult.ReadError(status)
        }

        if (bytes.size > PortableConfigCodec.MAX_CONFIG_BYTES) {
            val reason = "config.json exceeds 16 KiB safety limit"
            recordStatus("Rejected: $reason")
            return ConfigSyncResult.Rejected(reason)
        }

        val contentHash = sha256Hex(bytes)
        val previousHash = prefs.getString(KEY_LAST_HASH, null)
        if (!shouldApplyContent(contentHash, previousHash, force)) {
            return ConfigSyncResult.Unchanged
        }

        return when (val parsed = PortableConfigCodec.parse(String(bytes, Charsets.UTF_8))) {
            is ConfigParseResult.Valid -> {
                comfortPrefs.applyPortableConfig(parsed.config)
                prefs.edit()
                    .putString(KEY_LAST_HASH, contentHash)
                    .putString(KEY_LAST_STATUS, "Synced (orientation=${parsed.config.orientation.name}, resume=${parsed.config.resumeTimeoutHours}h, captions=${parsed.config.pictureCaptionMode.name})")
                    .apply()
                ConfigSyncResult.Applied(parsed.config, CONFIG_FILENAME)
            }
            is ConfigParseResult.Invalid -> {
                recordStatus("Rejected: ${parsed.reason}")
                ConfigSyncResult.Rejected(parsed.reason)
            }
        }
    }

    private fun findConfigDocumentUri(treeUri: Uri): Uri? {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        // 1. Direct child config.json inside the linked folder (e.g. _DirtSimpleMedia/ or Settings/).
        findDirectChild(treeUri, rootDocId, CONFIG_FILENAME)?.let { return it }

        // 2. If caregiver selected a parent folder (e.g. SD root), check known config folder names.
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameCol) ?: continue
                val mime = cursor.getString(mimeCol) ?: ""
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR &&
                    KNOWN_CONFIG_FOLDERS.any { it.equals(name, ignoreCase = true) }
                ) {
                    val subDocId = cursor.getString(idCol) ?: continue
                    findDirectChild(treeUri, subDocId, CONFIG_FILENAME)?.let { return it }
                }
            }
        }
        return null
    }

    private fun findDirectChild(treeUri: Uri, parentDocId: String, targetName: String): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameCol) ?: continue
                val mime = cursor.getString(mimeCol) ?: ""
                if (mime != DocumentsContract.Document.MIME_TYPE_DIR && name.equals(targetName, ignoreCase = true)) {
                    val docId = cursor.getString(idCol) ?: continue
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                }
            }
        }
        return null
    }

    private fun readBoundedBytes(uri: Uri): ByteArray? =
        resolver.openInputStream(uri)?.use { stream ->
            val buf = ByteArray(PortableConfigCodec.MAX_CONFIG_BYTES + 1)
            var total = 0
            while (total < buf.size) {
                val n = stream.read(buf, total, buf.size - total)
                if (n <= 0) break
                total += n
            }
            buf.copyOf(total)
        }

    private fun recordStatus(status: String) {
        prefs.edit().putString(KEY_LAST_STATUS, status).apply()
    }

    companion object {
        private const val PREFS_NAME = "config_folder_sync"
        private const val KEY_TREE_URI = "config_tree_uri"
        private const val KEY_LAST_HASH = "last_applied_sha256"
        private const val KEY_LAST_STATUS = "last_sync_status"
        const val CONFIG_FILENAME = "config.json"
        val KNOWN_CONFIG_FOLDERS = listOf("_DirtSimpleMedia", "DirtSimpleMedia", "Settings")

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }

        fun shouldApplyContent(newHash: String, lastAppliedHash: String?, force: Boolean): Boolean =
            force || lastAppliedHash == null || !newHash.equals(lastAppliedHash, ignoreCase = true)
    }
}
