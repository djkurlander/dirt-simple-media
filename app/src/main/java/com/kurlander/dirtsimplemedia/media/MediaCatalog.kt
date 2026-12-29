package com.kurlander.dirtsimplemedia.media

import com.kurlander.dirtsimplemedia.Collection
import com.kurlander.dirtsimplemedia.policy.FolderMode
import com.kurlander.dirtsimplemedia.policy.FolderSortOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure JVM rules for folder/collection path isolation, sorting, deduplication,
 * subfolder browsing (with up-to-12 sorted composite cover entries), and portable identities.
 */
object MediaCatalog {
    private val videoExtensions = setOf("mp4", "m4v", "mkv", "webm", "mov", "3gp")
    private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "heic", "heif")
    private val audioExtensions = setOf("m4a")
    private val audioMimeTypes = setOf("audio/mp4", "audio/x-m4a", "audio/mp4a-latm")
    private val naturalTokenRegex = Regex("(\\d+|\\D+)")
    private const val LIVE_PHOTO_MAX_DURATION_MS = 3_500L
    const val MAX_COMPOSITE_COVER_ITEMS = 12

    fun kindFor(collection: Collection): MediaKind = when (collection) {
        Collection.MOVIES, Collection.YOUTUBE -> MediaKind.VIDEO
        Collection.PICTURES -> MediaKind.IMAGE
    }

    fun modeFor(collection: Collection): FolderMode = when (collection) {
        Collection.MOVIES, Collection.YOUTUBE -> FolderMode.VIDEO
        Collection.PICTURES -> FolderMode.GALLERY
    }

    /**
     * Classifies a file within [mode] as IMAGE, VIDEO, or AUDIO, or returns null
     * if hidden/control or unsupported for that folder presentation mode.
     */
    fun detectKind(mode: FolderMode, mimeType: String?, displayName: String): MediaKind? {
        if (isHiddenOrControlFile(displayName)) return null
        val ext = displayName.substringAfterLast('.', "").lowercase()
        val mime = mimeType?.lowercase().orEmpty()
        return when (mode) {
            FolderMode.VIDEO -> {
                if (ext in videoExtensions || mime.startsWith("video/")) MediaKind.VIDEO else null
            }
            FolderMode.GALLERY -> when {
                ext in imageExtensions || mime.startsWith("image/") -> MediaKind.IMAGE
                ext in videoExtensions || mime.startsWith("video/") -> MediaKind.VIDEO
                ext in audioExtensions || mime in audioMimeTypes -> MediaKind.AUDIO
                else -> null
            }
            FolderMode.CHOICE -> {
                if (ext in imageExtensions || mime.startsWith("image/")) MediaKind.IMAGE else null
            }
        }
    }

    fun detectKind(collection: Collection, mimeType: String?, displayName: String): MediaKind? =
        detectKind(modeFor(collection), mimeType, displayName)

    fun fileStem(displayName: String): String {
        val trimmed = displayName.trim()
        val dot = trimmed.lastIndexOf('.')
        return if (dot > 0) trimmed.substring(0, dot) else trimmed
    }

    /**
     * Extracts the top-level folder name from a MediaStore relative path (e.g. "Choices/Restaurants/" -> "Choices").
     * Returns null for root/invalid/traversal paths.
     */
    fun extractTopLevelFolder(relativePath: String): String? {
        val cleaned = relativePath.trim().replace('\\', '/').trimEnd('/')
        if (cleaned.isEmpty() || cleaned.startsWith('/')) return null
        val segments = cleaned.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty() || segments.any { it == "." || it == ".." }) return null
        return segments[0]
    }

    /**
     * Extracts subfolder path under [rootFolder] (e.g. root="Choices", path="Choices/Restaurants/" -> "Restaurants").
     * Returns null if [relativePath] does not belong to [rootFolder] or contains unsafe segments.
     */
    fun normalizeSubfolder(rootFolder: String, relativePath: String): String? {
        val cleaned = relativePath.trim().replace('\\', '/').trimEnd('/')
        if (cleaned.isEmpty() || cleaned.startsWith('/')) return null
        val segments = cleaned.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty() || segments.any { it == "." || it == ".." }) return null
        if (!segments[0].equals(rootFolder, ignoreCase = true)) return null
        return segments.drop(1).joinToString("/")
    }

    fun normalizeSubfolder(collection: Collection, relativePath: String): String? =
        normalizeSubfolder(collection.folder, relativePath)

    fun stableId(rootFolder: String, relativeSubfolder: String, displayName: String): String {
        val normRoot = rootFolder.trim('/').lowercase()
        val normFolder = relativeSubfolder.trim('/').lowercase()
        val normName = displayName.trim().lowercase()
        return if (normFolder.isEmpty()) {
            "$normRoot/$normName"
        } else {
            "$normRoot/$normFolder/$normName"
        }
    }

    fun stableId(collection: Collection, relativeSubfolder: String, displayName: String): String =
        stableId(collection.folder, relativeSubfolder, displayName)

    fun humanTitle(displayName: String): String {
        val trimmed = displayName.trim()
        val dot = trimmed.lastIndexOf('.')
        val stem = if (dot > 0) trimmed.substring(0, dot) else trimmed
        return stem.replace('_', ' ').replace(Regex("\\s+"), " ").trim().ifEmpty { trimmed }
    }

    fun isHiddenOrControlFile(displayName: String): Boolean {
        val trimmed = displayName.trim()
        return trimmed.isEmpty() || trimmed.startsWith('.') || trimmed.equals(".nomedia", ignoreCase = true)
    }

    fun isSupportedMedia(collection: Collection, mimeType: String?, displayName: String): Boolean =
        detectKind(collection, mimeType, displayName) != null

    fun effectiveTimestampMs(entry: MediaEntry): Long =
        if (entry.dateTakenMs > 0L) entry.dateTakenMs else entry.dateModifiedSec * 1000L

    fun compareEntries(a: MediaEntry, b: MediaEntry, sortOrder: FolderSortOrder): Int {
        val byOrder = when (sortOrder) {
            FolderSortOrder.NAME -> 0
            FolderSortOrder.NEWEST -> effectiveTimestampMs(b).compareTo(effectiveTimestampMs(a))
            FolderSortOrder.OLDEST -> effectiveTimestampMs(a).compareTo(effectiveTimestampMs(b))
        }
        if (byOrder != 0) return byOrder
        val titleCmp = compareNatural(a.title, b.title)
        return if (titleCmp != 0) titleCmp else compareNatural(a.displayName, b.displayName)
    }

    fun deduplicateAndSort(
        items: List<MediaEntry>,
        sortOrder: FolderSortOrder = FolderSortOrder.NAME,
        suppressLivePhotoCompanions: Boolean = true
    ): List<MediaEntry> {
        val byId = LinkedHashMap<String, MediaEntry>()
        for (item in items) {
            val existing = byId[item.stableId]
            if (existing == null || (existing.source == MediaSource.SAF && item.source == MediaSource.MEDIASTORE)) {
                byId[item.stableId] = item
            }
        }
        val deduplicated = byId.values.toList()
        val imageStems = if (suppressLivePhotoCompanions) {
            deduplicated
                .filter { it.kind == MediaKind.IMAGE }
                .map {
                    Triple(
                        it.rootFolder.trim('/').lowercase(),
                        it.relativeSubfolder.trim('/').lowercase(),
                        fileStem(it.displayName).lowercase()
                    )
                }
                .toSet()
        } else {
            emptySet()
        }

        return deduplicated
            .filterNot { entry ->
                if (!suppressLivePhotoCompanions || entry.kind != MediaKind.VIDEO) {
                    false
                } else {
                    val ext = entry.displayName.substringAfterLast('.', "").lowercase()
                    val stemKey = Triple(
                        entry.rootFolder.trim('/').lowercase(),
                        entry.relativeSubfolder.trim('/').lowercase(),
                        fileStem(entry.displayName).lowercase()
                    )
                    ext == "mov" && stemKey in imageStems && entry.durationMs <= LIVE_PHOTO_MAX_DURATION_MS
                }
            }
            .sortedWith { a, b ->
                val folderCmp = compareNatural(a.relativeSubfolder, b.relativeSubfolder)
                if (folderCmp != 0) folderCmp else compareEntries(a, b, sortOrder)
            }
    }

    /**
     * Lists immediate subfolders (first) and files (second) under [currentSubfolder].
     * Each subfolder collects up to [MAX_COMPOSITE_COVER_ITEMS] cover entries ordered by [sortOrder].
     */
    fun listAtFolder(
        items: List<MediaEntry>,
        currentSubfolder: String = "",
        sortOrder: FolderSortOrder = FolderSortOrder.NAME
    ): List<BrowserNode> {
        val prefix = currentSubfolder.trim('/')
        val childFolderItems = LinkedHashMap<String, MutableList<MediaEntry>>()
        val directFiles = mutableListOf<MediaEntry>()

        for (item in items) {
            val itemFolder = item.relativeSubfolder.trim('/')
            if (itemFolder.equals(prefix, ignoreCase = true)) {
                directFiles.add(item)
                continue
            }
            val remainder = when {
                prefix.isEmpty() -> itemFolder
                itemFolder.lowercase().startsWith(prefix.lowercase() + "/") ->
                    itemFolder.substring(prefix.length + 1)
                else -> continue
            }
            val immediateChild = remainder.substringBefore('/')
            if (immediateChild.isNotEmpty()) {
                val childPath = if (prefix.isEmpty()) immediateChild else "$prefix/$immediateChild"
                val key = childPath.lowercase()
                childFolderItems.getOrPut(key) { mutableListOf() }.add(item)
            }
        }

        val folderNodes = childFolderItems.values.map { group ->
            val firstFolder = group.first().relativeSubfolder.trim('/')
            val rem = if (prefix.isEmpty()) firstFolder else firstFolder.substring(prefix.length + 1)
            val displayChild = rem.substringBefore('/')
            val childPath = if (prefix.isEmpty()) displayChild else "$prefix/$displayChild"
            val sortedCovers = group
                .filter { it.kind != MediaKind.AUDIO }
                .sortedWith { a, b -> compareEntries(a, b, sortOrder) }
                .take(MAX_COMPOSITE_COVER_ITEMS)
            BrowserNode.FolderNode(
                name = displayChild,
                subfolderPath = childPath,
                itemCount = group.size,
                coverEntry = sortedCovers.firstOrNull() ?: group.firstOrNull(),
                coverEntries = sortedCovers
            )
        }.sortedWith { a, b -> compareNatural(a.name, b.name) }

        val fileNodes = directFiles
            .sortedWith { a, b -> compareEntries(a, b, sortOrder) }
            .map { BrowserNode.FileNode(it) }

        return folderNodes + fileNodes
    }

    fun parentSubfolder(currentSubfolder: String): String? {
        val trimmed = currentSubfolder.trim('/')
        if (trimmed.isEmpty()) return null
        val slash = trimmed.lastIndexOf('/')
        return if (slash < 0) "" else trimmed.substring(0, slash)
    }

    fun compareNatural(a: String, b: String): Int {
        val ta = naturalTokenRegex.findAll(a.lowercase()).map { it.value }.toList()
        val tb = naturalTokenRegex.findAll(b.lowercase()).map { it.value }.toList()
        val count = minOf(ta.size, tb.size)
        for (i in 0 until count) {
            val sa = ta[i]
            val sb = tb[i]
            if (sa == sb) continue
            val na = sa.toBigIntegerOrNull()
            val nb = sb.toBigIntegerOrNull()
            val cmp = if (na != null && nb != null) na.compareTo(nb) else sa.compareTo(sb)
            if (cmp != 0) return cmp
        }
        return ta.size.compareTo(tb.size)
    }

    fun formatDuration(durationMs: Long): String {
        if (durationMs <= 0L) return ""
        val totalSec = durationMs / 1000L
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }

    /**
     * Formats the capture date (preferring MediaStore DATE_TAKEN over file modified timestamp).
     * Returns an empty string if neither timestamp is valid.
     */
    fun formatMediaDate(
        dateTakenMs: Long,
        dateModifiedSec: Long,
        locale: Locale = Locale.getDefault(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val epochMs = when {
            dateTakenMs > 0L -> dateTakenMs
            dateModifiedSec > 0L -> dateModifiedSec * 1000L
            else -> return ""
        }
        val fmt = SimpleDateFormat("MMM d, yyyy", locale).apply {
            this.timeZone = timeZone
        }
        return fmt.format(Date(epochMs))
    }
}
