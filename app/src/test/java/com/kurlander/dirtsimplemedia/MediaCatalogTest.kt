package com.kurlander.dirtsimplemedia

import com.kurlander.dirtsimplemedia.config.FolderTileConfig
import com.kurlander.dirtsimplemedia.media.BrowserNode
import com.kurlander.dirtsimplemedia.media.LibraryTileResolver
import com.kurlander.dirtsimplemedia.media.MediaCatalog
import com.kurlander.dirtsimplemedia.media.MediaEntry
import com.kurlander.dirtsimplemedia.media.MediaKind
import com.kurlander.dirtsimplemedia.media.MediaSource
import com.kurlander.dirtsimplemedia.media.PlaybackProgressStore
import com.kurlander.dirtsimplemedia.media.TapDebouncer
import com.kurlander.dirtsimplemedia.policy.FolderMode
import com.kurlander.dirtsimplemedia.policy.FolderSortOrder
import com.kurlander.dirtsimplemedia.policy.PictureCaptionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

class MediaCatalogTest {
    @Test fun normalizeSubfolderIsolatesCollectionsAndRejectsTraversal() {
        assertEquals("", MediaCatalog.normalizeSubfolder(Collection.MOVIES, "Movies/"))
        assertEquals("Family/2025", MediaCatalog.normalizeSubfolder(Collection.MOVIES, "Movies/Family/2025/"))
        assertEquals("Nature", MediaCatalog.normalizeSubfolder(Collection.YOUTUBE, "youtube/Nature/"))
        assertNull(MediaCatalog.normalizeSubfolder(Collection.MOVIES, "YouTube/Nature/"))
        assertNull(MediaCatalog.normalizeSubfolder(Collection.YOUTUBE, "Movies/Family/"))
        assertNull(MediaCatalog.normalizeSubfolder(Collection.PICTURES, "DCIM/Camera/"))
        assertNull(MediaCatalog.normalizeSubfolder(Collection.MOVIES, "Movies/../YouTube/"))
        assertNull(MediaCatalog.normalizeSubfolder(Collection.MOVIES, "/Movies/"))
    }

    @Test fun supportedMediaFiltersControlFilesAndClassifiesPicturesMedia() {
        assertTrue(MediaCatalog.isSupportedMedia(Collection.MOVIES, "video/mp4", "Sample.mp4"))
        assertTrue(MediaCatalog.isSupportedMedia(Collection.YOUTUBE, null, "Clip.MP4"))
        assertEquals(MediaKind.IMAGE, MediaCatalog.detectKind(Collection.PICTURES, "image/jpeg", "Photo.jpg"))
        assertEquals(MediaKind.IMAGE, MediaCatalog.detectKind(Collection.PICTURES, null, "IMG_0001.HEIC"))
        assertEquals(MediaKind.VIDEO, MediaCatalog.detectKind(Collection.PICTURES, "video/quicktime", "IMG_0002.MOV"))
        assertEquals(MediaKind.VIDEO, MediaCatalog.detectKind(Collection.PICTURES, "video/mp4", "Clip.mp4"))
        assertEquals(MediaKind.VIDEO, MediaCatalog.detectKind(Collection.PICTURES, null, "Home.m4v"))
        assertEquals(MediaKind.AUDIO, MediaCatalog.detectKind(Collection.PICTURES, "audio/mp4", "Memo.m4a"))
        assertFalse(MediaCatalog.isSupportedMedia(Collection.MOVIES, "image/jpeg", "Poster.jpg"))
        assertFalse(MediaCatalog.isSupportedMedia(Collection.MOVIES, "audio/mp4", "Memo.m4a"))
        assertFalse(MediaCatalog.isSupportedMedia(Collection.YOUTUBE, "audio/mp4", "Memo.m4a"))
        assertFalse(MediaCatalog.isSupportedMedia(Collection.MOVIES, "video/mp4", ".hidden.mp4"))
        assertFalse(MediaCatalog.isSupportedMedia(Collection.PICTURES, null, ".nomedia"))
    }

    @Test fun picturesHidesShortLivePhotoMovCompanionButKeepsRealVideosAndAudio() {
        val entries = listOf(
            entry(Collection.PICTURES, "Trips", "IMG_1001.HEIC", kind = MediaKind.IMAGE),
            entry(Collection.PICTURES, "Trips", "IMG_1001.MOV", kind = MediaKind.VIDEO, durationMs = 2_200L),
            entry(Collection.PICTURES, "Trips", "IMG_1002.jpg", kind = MediaKind.IMAGE),
            entry(Collection.PICTURES, "Trips", "IMG_1002.mov", kind = MediaKind.VIDEO, durationMs = 12_000L),
            entry(Collection.PICTURES, "Trips", "Camera_Clip.mov", kind = MediaKind.VIDEO, durationMs = 2_000L),
            entry(Collection.PICTURES, "Trips", "Voice_Note.m4a", kind = MediaKind.AUDIO, durationMs = 3_000L)
        )
        val result = MediaCatalog.deduplicateAndSort(entries)
        assertEquals(
            listOf("Camera_Clip.mov", "IMG_1001.HEIC", "IMG_1002.jpg", "IMG_1002.mov", "Voice_Note.m4a"),
            result.map { it.displayName }
        )
    }

    @Test fun deduplicationPrefersMediaStoreAndSortsNaturally() {
        val entries = listOf(
            entry(Collection.MOVIES, "", "Episode_10.mp4", MediaSource.MEDIASTORE),
            entry(Collection.MOVIES, "", "Episode_2.mp4", MediaSource.SAF),
            entry(Collection.MOVIES, "", "Episode_2.mp4", MediaSource.MEDIASTORE),
            entry(Collection.MOVIES, "", "Episode_1.mp4", MediaSource.MEDIASTORE)
        )
        val sorted = MediaCatalog.deduplicateAndSort(entries)
        assertEquals(listOf("Episode 1", "Episode 2", "Episode 10"), sorted.map { it.title })
        assertEquals(MediaSource.MEDIASTORE, sorted[1].source)
    }

    @Test fun listAtFolderShowsSubfoldersFirstAndNavigatesParent() {
        val entries = MediaCatalog.deduplicateAndSort(
            listOf(
                entry(Collection.PICTURES, "", "Zeta.jpg"),
                entry(Collection.PICTURES, "", "Alpha.jpg"),
                entry(Collection.PICTURES, "Trips", "Beach.jpg"),
                entry(Collection.PICTURES, "Trips/2025", "Cabin.jpg")
            )
        )

        val rootNodes = MediaCatalog.listAtFolder(entries, "")
        assertEquals(3, rootNodes.size)
        val folder = rootNodes[0] as BrowserNode.FolderNode
        assertEquals("Trips", folder.name)
        assertEquals("Trips", folder.subfolderPath)
        assertEquals(2, folder.itemCount)
        assertEquals("Alpha", (rootNodes[1] as BrowserNode.FileNode).entry.title)
        assertEquals("Zeta", (rootNodes[2] as BrowserNode.FileNode).entry.title)

        val tripsNodes = MediaCatalog.listAtFolder(entries, "Trips")
        assertEquals(2, tripsNodes.size)
        assertEquals("2025", (tripsNodes[0] as BrowserNode.FolderNode).name)
        assertEquals("Beach", (tripsNodes[1] as BrowserNode.FileNode).entry.title)

        assertNull(MediaCatalog.parentSubfolder(""))
        assertEquals("", MediaCatalog.parentSubfolder("Trips"))
        assertEquals("Trips", MediaCatalog.parentSubfolder("Trips/2025"))
    }

    @Test fun playbackProgressThresholdsExpirationAndTapDebouncer() {
        assertEquals(0L, PlaybackProgressStore.computeStoredPositionMs(4_000L, 120_000L))
        assertEquals(45_000L, PlaybackProgressStore.computeStoredPositionMs(45_000L, 120_000L))
        assertEquals(0L, PlaybackProgressStore.computeStoredPositionMs(115_000L, 120_000L))

        val base = 1_700_000_000_000L
        val twelveHours = 12L * 3_600_000L
        // Within 12-hour window -> resumes
        assertEquals(45_000L, PlaybackProgressStore.resolveResumePositionMs(45_000L, base, base + 6L * 3_600_000L, twelveHours))
        // Past 12-hour window -> expires to start
        assertEquals(0L, PlaybackProgressStore.resolveResumePositionMs(45_000L, base, base + twelveHours + 1L, twelveHours))
        // Disabled (0) -> never resumes
        assertEquals(0L, PlaybackProgressStore.resolveResumePositionMs(45_000L, base, base + 1_000L, 0L))
        // Always (-1) -> resumes even days later
        assertEquals(45_000L, PlaybackProgressStore.resolveResumePositionMs(45_000L, base, base + 10L * 86_400_000L, -1L))
        // Backward offline clock jump -> expires safely
        assertEquals(0L, PlaybackProgressStore.resolveResumePositionMs(45_000L, base, base - 60_000L, twelveHours))
        // Missing timestamp -> expires safely
        assertEquals(0L, PlaybackProgressStore.resolveResumePositionMs(45_000L, 0L, base, twelveHours))

        val debouncer = TapDebouncer(minIntervalMs = 350L)
        assertTrue(debouncer.shouldAccept(1_000L))
        assertFalse(debouncer.shouldAccept(1_200L))
        assertTrue(debouncer.shouldAccept(1_400L))
    }

    @Test fun formatMediaDatePrefersDateTakenAndFallsBackToModified() {
        val utc = TimeZone.getTimeZone("UTC")
        // 2024-06-14 12:00:00 UTC = 1718366400000 ms
        val takenMs = 1_718_366_400_000L
        // 2026-01-02 12:00:00 UTC = 1767355200 sec
        val modSec = 1_767_355_200L
        assertEquals("Jun 14, 2024", MediaCatalog.formatMediaDate(takenMs, modSec, Locale.US, utc))
        assertEquals("Jan 2, 2026", MediaCatalog.formatMediaDate(0L, modSec, Locale.US, utc))
        assertEquals("", MediaCatalog.formatMediaDate(0L, 0L, Locale.US, utc))
    }

    @Test fun choiceFolderCollectsUpTo12SortedCompositeCoverEntries() {
        val entries = (1..15).map { idx ->
            MediaEntry(
                stableId = MediaCatalog.stableId("Choices", "Restaurants", "Place_$idx.png"),
                collection = Collection.PICTURES,
                relativeSubfolder = "Restaurants",
                displayName = "Place_$idx.png",
                title = MediaCatalog.humanTitle("Place_$idx.png"),
                contentUriString = "content://example/place_$idx",
                mimeType = "image/png",
                kind = MediaKind.IMAGE,
                dateTakenMs = idx * 1_000L,
                rootFolder = "Choices"
            )
        }

        val byName = MediaCatalog.listAtFolder(entries, "", FolderSortOrder.NAME)
        val folderByName = byName.single() as BrowserNode.FolderNode
        assertEquals(15, folderByName.itemCount)
        assertEquals(12, folderByName.coverEntries.size)
        assertEquals("Place 1", folderByName.coverEntries.first().title)
        assertEquals("Place 12", folderByName.coverEntries.last().title)

        val byNewest = MediaCatalog.listAtFolder(entries, "", FolderSortOrder.NEWEST)
        val folderByNewest = byNewest.single() as BrowserNode.FolderNode
        assertEquals("Place 15", folderByNewest.coverEntries.first().title)
        assertEquals("Place 4", folderByNewest.coverEntries.last().title)
    }

    @Test fun tileResolverAppliesConfigOrderAppendsDiscoveredAndSkipsAdminFolders() {
        assertTrue(LibraryTileResolver.isIgnoredTopFolder("_DirtSimpleMedia"))
        assertTrue(LibraryTileResolver.isIgnoredTopFolder("Settings"))
        assertTrue(LibraryTileResolver.isIgnoredTopFolder("Android"))
        assertTrue(LibraryTileResolver.isIgnoredTopFolder(".Trash"))
        assertFalse(LibraryTileResolver.isIgnoredTopFolder("Choices"))

        val configured = listOf(
            FolderTileConfig("Movies", mode = FolderMode.VIDEO, colorHex = "#1E5AA8"),
            FolderTileConfig("Pictures", mode = FolderMode.GALLERY, captions = PictureCaptionMode.NONE),
            FolderTileConfig("YouTube", mode = FolderMode.VIDEO),
            FolderTileConfig("Choices", mode = FolderMode.CHOICE, captions = PictureCaptionMode.TITLE, colorHex = "#7B4B94"),
            FolderTileConfig("SecretAdmin", hidden = true)
        )
        val discovered = linkedMapOf(
            "Movies" to FolderMode.VIDEO,
            "Cartoons" to FolderMode.VIDEO,
            "SecretAdmin" to FolderMode.GALLERY,
            "_DirtSimpleMedia" to FolderMode.GALLERY
        )
        val tiles = LibraryTileResolver.resolveTiles(configured, discovered, PictureCaptionMode.NONE)
        assertEquals(listOf("Movies", "Pictures", "YouTube", "Choices", "Cartoons"), tiles.map { it.folder })
        assertEquals(FolderMode.CHOICE, tiles[3].mode)
        assertEquals(PictureCaptionMode.TITLE, tiles[3].captionMode)
        assertEquals(0xFF7B4B94.toInt(), tiles[3].colorInt)
        assertEquals(FolderMode.VIDEO, tiles[4].mode)
    }

    private fun entry(
        collection: Collection,
        subfolder: String,
        name: String,
        source: MediaSource = MediaSource.MEDIASTORE,
        kind: MediaKind = MediaCatalog.kindFor(collection),
        durationMs: Long = 0L
    ) = MediaEntry(
        stableId = MediaCatalog.stableId(collection, subfolder, name),
        collection = collection,
        relativeSubfolder = subfolder,
        displayName = name,
        title = MediaCatalog.humanTitle(name),
        contentUriString = "content://example/$name",
        mimeType = when (kind) {
            MediaKind.IMAGE -> "image/jpeg"
            MediaKind.VIDEO -> "video/mp4"
            MediaKind.AUDIO -> "audio/mp4"
        },
        kind = kind,
        durationMs = durationMs,
        source = source
    )
}
