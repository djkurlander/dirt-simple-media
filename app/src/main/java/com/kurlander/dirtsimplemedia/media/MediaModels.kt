package com.kurlander.dirtsimplemedia.media

import com.kurlander.dirtsimplemedia.Collection

enum class MediaKind { VIDEO, IMAGE, AUDIO }

enum class MediaSource { MEDIASTORE, SAF }

data class MediaEntry(
    val stableId: String,
    val collection: Collection,
    val relativeSubfolder: String,
    val displayName: String,
    val title: String,
    val contentUriString: String,
    val mimeType: String,
    val kind: MediaKind,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val dateModifiedSec: Long = 0L,
    val dateTakenMs: Long = 0L,
    val source: MediaSource = MediaSource.MEDIASTORE,
    val rootFolder: String = collection.folder
)

sealed class BrowserNode {
    data class FolderNode(
        val name: String,
        val subfolderPath: String,
        val itemCount: Int,
        val coverEntry: MediaEntry?,
        val coverEntries: List<MediaEntry> = listOfNotNull(coverEntry)
    ) : BrowserNode()

    data class FileNode(
        val entry: MediaEntry
    ) : BrowserNode()
}

enum class LibraryStatus {
    READY,
    NO_REMOVABLE_CARD,
    PERMISSION_REQUIRED,
    EMPTY
}

data class LibrarySnapshot(
    val collection: Collection,
    val status: LibraryStatus,
    val items: List<MediaEntry>,
    val removableVolumesFound: List<String>,
    val usedSafFallback: Boolean
)
