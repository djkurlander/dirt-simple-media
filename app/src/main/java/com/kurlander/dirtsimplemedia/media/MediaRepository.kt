package com.kurlander.dirtsimplemedia.media

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.kurlander.dirtsimplemedia.Collection
import com.kurlander.dirtsimplemedia.policy.FolderMode
import com.kurlander.dirtsimplemedia.policy.FolderSortOrder
import com.kurlander.dirtsimplemedia.policy.PictureCaptionMode

/**
 * Read-only media discovery for removable microSD volumes via MediaStore,
 * with Storage Access Framework (SAF) fallback for built-in collections.
 * Supports both classic collections (Movies, Pictures, YouTube) and dynamic
 * auto-detected / config.json folders (e.g., Choices) while keeping folders isolated.
 */
class MediaRepository(
    context: Context,
    private val safFolderStore: SafFolderStore = SafFolderStore(context)
) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val storageManager = appContext.getSystemService(StorageManager::class.java)

    /** Returns mounted removable MediaStore volume names (excluding primary internal storage). */
    fun mountedRemovableVolumes(): List<String> {
        val mediaStoreRemovable = try {
            MediaStore.getExternalVolumeNames(appContext)
                .filter { !it.equals(MediaStore.VOLUME_EXTERNAL_PRIMARY, ignoreCase = true) }
        } catch (_: Exception) {
            emptyList()
        }
        if (mediaStoreRemovable.isNotEmpty()) {
            return mediaStoreRemovable.sorted()
        }
        // Fallback check via StorageManager in case MediaStore has not indexed a newly mounted card yet.
        val mountedRemovableUuids = storageManager.storageVolumes
            .filter { it.isRemovable && it.state == Environment.MEDIA_MOUNTED }
            .mapNotNull { it.uuid?.lowercase() }
        return mountedRemovableUuids.sorted()
    }

    /**
     * Auto-discovers top-level media folders on mounted removable microSD volumes via MediaStore,
     * skipping OS/admin folders, and infers VIDEO vs GALLERY mode from their contents.
     */
    fun discoverRemovableTopFolders(): Map<String, FolderMode> {
        val volumes = mountedRemovableVolumes()
        if (volumes.isEmpty()) return emptyMap()

        val displayByLower = LinkedHashMap<String, String>()
        val videoCounts = mutableMapOf<String, Int>()
        val imageCounts = mutableMapOf<String, Int>()
        val projection = arrayOf(MediaStore.MediaColumns.RELATIVE_PATH)

        for (volume in volumes) {
            if (StoragePermissions.hasAnyAccessFor(appContext, FolderMode.VIDEO)) {
                scanTopFolders(MediaStore.Video.Media.getContentUri(volume), projection, displayByLower, videoCounts)
            }
            if (StoragePermissions.hasAnyAccessFor(appContext, FolderMode.CHOICE)) {
                scanTopFolders(MediaStore.Images.Media.getContentUri(volume), projection, displayByLower, imageCounts)
            }
        }

        val out = LinkedHashMap<String, FolderMode>()
        for ((lower, originalName) in displayByLower) {
            val vids = videoCounts[lower] ?: 0
            val imgs = imageCounts[lower] ?: 0
            val inferred = if (vids > 0 && imgs == 0) FolderMode.VIDEO else FolderMode.GALLERY
            out[originalName] = LibraryTileResolver.defaultModeForFolder(originalName, inferred)
        }
        return out
    }

    private fun scanTopFolders(
        tableUri: Uri,
        projection: Array<String>,
        displayByLower: MutableMap<String, String>,
        counts: MutableMap<String, Int>
    ) {
        try {
            resolver.query(tableUri, projection, null, null, null)?.use { cursor ->
                val pathCol = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                if (pathCol < 0) return
                while (cursor.moveToNext()) {
                    val rel = cursor.getString(pathCol) ?: continue
                    val top = MediaCatalog.extractTopLevelFolder(rel) ?: continue
                    if (LibraryTileResolver.isIgnoredTopFolder(top)) continue
                    val lower = top.lowercase()
                    displayByLower.putIfAbsent(lower, top)
                    counts[lower] = (counts[lower] ?: 0) + 1
                }
            }
        } catch (_: SecurityException) {
        } catch (_: IllegalArgumentException) {
        }
    }

    fun loadCollection(collection: Collection): LibrarySnapshot =
        loadTile(LibraryTileResolver.defaultTileFor(collection, PictureCaptionMode.DEFAULT))

    fun loadTile(tile: LibraryTile): LibrarySnapshot {
        val removableVolumes = mountedRemovableVolumes()
        val builtinCol = tile.matchingBuiltinCollection()
        val safUri = builtinCol?.let { safFolderStore.getValidTreeUri(it) }
        val hasPerm = StoragePermissions.hasAnyAccessFor(appContext, tile.mode)
        val fallbackCollection = builtinCol ?: when (tile.mode) {
            FolderMode.VIDEO -> Collection.MOVIES
            FolderMode.GALLERY, FolderMode.CHOICE -> Collection.PICTURES
        }

        val collected = mutableListOf<MediaEntry>()
        var usedSaf = false

        if (hasPerm && removableVolumes.isNotEmpty()) {
            for (volume in removableVolumes) {
                collected.addAll(queryMediaStoreVolume(tile.folder, tile.mode, fallbackCollection, volume))
            }
        }

        if (safUri != null) {
            val safItems = querySafTree(tile.folder, tile.mode, fallbackCollection, safUri)
            if (safItems.isNotEmpty()) {
                usedSaf = true
                collected.addAll(safItems)
            }
        }

        val items = MediaCatalog.deduplicateAndSort(
            items = collected,
            sortOrder = tile.sort,
            suppressLivePhotoCompanions = tile.mode == FolderMode.GALLERY
        )
        val status = when {
            items.isNotEmpty() -> LibraryStatus.READY
            removableVolumes.isEmpty() && safUri == null -> LibraryStatus.NO_REMOVABLE_CARD
            !hasPerm && safUri == null -> LibraryStatus.PERMISSION_REQUIRED
            else -> LibraryStatus.EMPTY
        }
        return LibrarySnapshot(
            collection = fallbackCollection,
            status = status,
            items = items,
            removableVolumesFound = removableVolumes,
            usedSafFallback = usedSaf
        )
    }

    private fun queryMediaStoreVolume(
        rootFolder: String,
        mode: FolderMode,
        fallbackCollection: Collection,
        volumeName: String
    ): List<MediaEntry> {
        val kinds = when (mode) {
            FolderMode.VIDEO -> listOf(MediaKind.VIDEO)
            FolderMode.GALLERY -> listOf(MediaKind.IMAGE, MediaKind.VIDEO, MediaKind.AUDIO)
            FolderMode.CHOICE -> listOf(MediaKind.IMAGE)
        }
        val results = mutableListOf<MediaEntry>()
        for (kind in kinds) {
            results.addAll(queryMediaStoreTable(rootFolder, mode, fallbackCollection, volumeName, kind))
        }
        return results
    }

    private fun queryMediaStoreTable(
        rootFolder: String,
        mode: FolderMode,
        fallbackCollection: Collection,
        volumeName: String,
        kind: MediaKind
    ): List<MediaEntry> {
        val tableUri = when (kind) {
            MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(volumeName)
            MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(volumeName)
            MediaKind.AUDIO -> MediaStore.Audio.Media.getContentUri(volumeName)
        }
        val projection = when (kind) {
            MediaKind.VIDEO -> arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.DATE_TAKEN,
                MediaStore.Video.VideoColumns.DURATION
            )
            MediaKind.AUDIO -> arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.Audio.AudioColumns.DURATION
            )
            MediaKind.IMAGE -> arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.DATE_TAKEN
            )
        }

        val results = mutableListOf<MediaEntry>()
        try {
            resolver.query(tableUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val pathCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val modCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                val dateTakenCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
                val durCol = when (kind) {
                    MediaKind.VIDEO -> cursor.getColumnIndex(MediaStore.Video.VideoColumns.DURATION)
                    MediaKind.AUDIO -> cursor.getColumnIndex(MediaStore.Audio.AudioColumns.DURATION)
                    MediaKind.IMAGE -> -1
                }

                while (cursor.moveToNext()) {
                    val displayName = cursor.getString(nameCol) ?: continue
                    val relativePath = cursor.getString(pathCol) ?: continue
                    val mimeType = cursor.getString(mimeCol)
                    val subfolder = MediaCatalog.normalizeSubfolder(rootFolder, relativePath) ?: continue
                    val detectedKind = MediaCatalog.detectKind(mode, mimeType, displayName) ?: continue
                    if (detectedKind != kind) continue

                    val id = cursor.getLong(idCol)
                    val itemUri = ContentUris.withAppendedId(tableUri, id)
                    val size = cursor.getLong(sizeCol)
                    val modified = cursor.getLong(modCol)
                    val dateTaken = if (dateTakenCol >= 0) cursor.getLong(dateTakenCol).coerceAtLeast(0L) else 0L
                    val duration = if (durCol >= 0) cursor.getLong(durCol) else 0L

                    results.add(
                        MediaEntry(
                            stableId = MediaCatalog.stableId(rootFolder, subfolder, displayName),
                            collection = fallbackCollection,
                            relativeSubfolder = subfolder,
                            displayName = displayName,
                            title = MediaCatalog.humanTitle(displayName),
                            contentUriString = itemUri.toString(),
                            mimeType = mimeType.orEmpty(),
                            kind = detectedKind,
                            durationMs = duration,
                            sizeBytes = size,
                            dateModifiedSec = modified,
                            dateTakenMs = dateTaken,
                            source = MediaSource.MEDIASTORE,
                            rootFolder = rootFolder
                        )
                    )
                }
            }
        } catch (_: SecurityException) {
            // Permission revoked or partial grant; caller receives results from permitted tables.
        } catch (_: IllegalArgumentException) {
            // Volume unmounted mid-query; handle gracefully.
        }
        return results
    }

    private fun querySafTree(
        rootFolder: String,
        mode: FolderMode,
        fallbackCollection: Collection,
        treeUri: Uri
    ): List<MediaEntry> {
        val rootDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        val results = mutableListOf<MediaEntry>()
        traverseSafDirectory(rootFolder, mode, fallbackCollection, treeUri, rootDocId, subfolder = "", depth = 0, out = results)
        return results
    }

    private fun traverseSafDirectory(
        rootFolder: String,
        mode: FolderMode,
        fallbackCollection: Collection,
        treeUri: Uri,
        parentDocId: String,
        subfolder: String,
        depth: Int,
        out: MutableList<MediaEntry>
    ) {
        if (depth > MAX_SAF_DEPTH) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val subdirs = mutableListOf<Pair<String, String>>()
        val files = mutableListOf<MediaEntry>()
        var hasNoMedia = false

        try {
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (cursor.moveToNext()) {
                    val docId = cursor.getString(idCol) ?: continue
                    val name = cursor.getString(nameCol) ?: continue
                    val mime = cursor.getString(mimeCol) ?: ""
                    if (name.equals(".nomedia", ignoreCase = true)) {
                        hasNoMedia = true
                        break
                    }
                    if (name.startsWith('.')) continue
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        val nextFolder = if (subfolder.isEmpty()) name else "$subfolder/$name"
                        subdirs.add(docId to nextFolder)
                    } else {
                        val detectedKind = MediaCatalog.detectKind(mode, mime, name)
                        if (detectedKind != null) {
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                            val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
                            val modMs = if (modCol >= 0) cursor.getLong(modCol) else 0L
                            files.add(
                                MediaEntry(
                                    stableId = MediaCatalog.stableId(rootFolder, subfolder, name),
                                    collection = fallbackCollection,
                                    relativeSubfolder = subfolder,
                                    displayName = name,
                                    title = MediaCatalog.humanTitle(name),
                                    contentUriString = docUri.toString(),
                                    mimeType = mime,
                                    kind = detectedKind,
                                    sizeBytes = size,
                                    dateModifiedSec = modMs / 1000L,
                                    source = MediaSource.SAF,
                                    rootFolder = rootFolder
                                )
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {
            return
        }

        if (hasNoMedia) return
        out.addAll(files)
        for ((childDocId, childPath) in subdirs) {
            traverseSafDirectory(rootFolder, mode, fallbackCollection, treeUri, childDocId, childPath, depth + 1, out)
        }
    }

    companion object {
        private const val MAX_SAF_DEPTH = 6
    }
}
