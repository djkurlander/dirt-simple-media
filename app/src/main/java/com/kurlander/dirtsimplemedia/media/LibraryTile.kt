package com.kurlander.dirtsimplemedia.media

import com.kurlander.dirtsimplemedia.Collection
import com.kurlander.dirtsimplemedia.config.FolderTileConfig
import com.kurlander.dirtsimplemedia.policy.FolderMode
import com.kurlander.dirtsimplemedia.policy.FolderSortOrder
import com.kurlander.dirtsimplemedia.policy.PictureCaptionMode
import com.kurlander.dirtsimplemedia.policy.SpeakMode

enum class TileIconKind {
    MOVIES,
    PICTURES,
    YOUTUBE,
    CHOICE
}

data class LibraryTile(
    val folder: String,
    val label: String,
    val mode: FolderMode,
    val sort: FolderSortOrder,
    val captionMode: PictureCaptionMode,
    val colorInt: Int,
    val iconKind: TileIconKind,
    val speakMode: SpeakMode = SpeakMode.DEFAULT
) {
    fun matchingBuiltinCollection(): Collection? =
        Collection.entries.firstOrNull { it.folder.equals(folder, ignoreCase = true) }
}

/**
 * Pure JVM resolver turning portable config.json folder entries + auto-detected SD card
 * folders into an ordered list of color-coded Home tiles.
 */
object LibraryTileResolver {
    private val ignoredSystemFolders = setOf(
        "android",
        "lost.dir",
        "dcim",
        "system volume information",
        "_dirtsimplemedia",
        "dirtsimplemedia",
        "settings",
        "alarms",
        "notifications",
        "ringtones",
        "podcasts",
        "audiobooks",
        "download",
        "downloads",
        "documents",
        "music"
    )

    private val palette = listOf(
        0xFF1E5AA8.toInt(), // Movies blue
        0xFF2A7B52.toInt(), // Pictures green
        0xFFB83B44.toInt(), // YouTube red
        0xFF7B4B94.toInt(), // Choices purple
        0xFFC06C1E.toInt(), // Warm amber
        0xFF1D7A85.toInt(), // Deep teal
        0xFF5E548E.toInt(), // Indigo
        0xFF3D6B35.toInt()  // Forest green
    )

    fun isIgnoredTopFolder(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.startsWith('.') || trimmed.startsWith('_')) return true
        return trimmed.lowercase() in ignoredSystemFolders
    }

    fun defaultModeForFolder(folder: String, discoveredMode: FolderMode? = null): FolderMode = when {
        folder.equals("Movies", ignoreCase = true) -> FolderMode.VIDEO
        folder.equals("YouTube", ignoreCase = true) -> FolderMode.VIDEO
        folder.equals("Pictures", ignoreCase = true) -> FolderMode.GALLERY
        folder.equals("Choices", ignoreCase = true) -> FolderMode.CHOICE
        discoveredMode != null -> discoveredMode
        else -> FolderMode.GALLERY
    }

    fun defaultColorForFolder(folder: String, fallbackIndex: Int): Int = when {
        folder.equals("Movies", ignoreCase = true) -> palette[0]
        folder.equals("Pictures", ignoreCase = true) -> palette[1]
        folder.equals("YouTube", ignoreCase = true) -> palette[2]
        folder.equals("Choices", ignoreCase = true) -> palette[3]
        else -> palette[fallbackIndex.mod(palette.size)]
    }

    fun iconKindFor(folder: String, mode: FolderMode): TileIconKind = when {
        folder.equals("YouTube", ignoreCase = true) -> TileIconKind.YOUTUBE
        folder.equals("Movies", ignoreCase = true) -> TileIconKind.MOVIES
        folder.equals("Pictures", ignoreCase = true) -> TileIconKind.PICTURES
        mode == FolderMode.CHOICE -> TileIconKind.CHOICE
        mode == FolderMode.VIDEO -> TileIconKind.MOVIES
        else -> TileIconKind.PICTURES
    }

    fun parseHexColorOrDefault(hex: String?, fallback: Int): Int {
        if (hex == null || hex.length != 7 || hex[0] != '#') return fallback
        val rgb = hex.substring(1).toIntOrNull(16) ?: return fallback
        return (0xFF shl 24) or (rgb and 0x00FFFFFF)
    }

    fun defaultTileFor(collection: Collection, globalPictureCaptionMode: PictureCaptionMode): LibraryTile {
        val mode = when (collection) {
            Collection.MOVIES, Collection.YOUTUBE -> FolderMode.VIDEO
            Collection.PICTURES -> FolderMode.GALLERY
        }
        val captions = if (mode == FolderMode.GALLERY) globalPictureCaptionMode else PictureCaptionMode.TITLE
        return LibraryTile(
            folder = collection.folder,
            label = collection.folder,
            mode = mode,
            sort = FolderSortOrder.NAME,
            captionMode = captions,
            colorInt = collection.color,
            iconKind = iconKindFor(collection.folder, mode)
        )
    }

    fun resolveTiles(
        configuredFolders: List<FolderTileConfig>,
        discoveredFolders: Map<String, FolderMode>,
        globalPictureCaptionMode: PictureCaptionMode = PictureCaptionMode.DEFAULT
    ): List<LibraryTile> {
        val result = mutableListOf<LibraryTile>()
        val handledLower = mutableSetOf<String>()
        val discoveredByLower = discoveredFolders.entries.associateBy({ it.key.lowercase() }, { it })

        // 1. Apply explicit config.json order first (if present).
        if (configuredFolders.isNotEmpty()) {
            for ((idx, cfg) in configuredFolders.withIndex()) {
                val lower = cfg.folder.lowercase()
                handledLower.add(lower)
                if (cfg.hidden) continue
                val discEntry = discoveredByLower[lower]
                val resolvedFolder = discEntry?.key ?: cfg.folder
                val mode = cfg.mode ?: defaultModeForFolder(resolvedFolder, discEntry?.value)
                val captionMode = cfg.captions ?: when (mode) {
                    FolderMode.GALLERY -> globalPictureCaptionMode
                    FolderMode.VIDEO, FolderMode.CHOICE -> PictureCaptionMode.TITLE
                }
                val color = parseHexColorOrDefault(
                    cfg.colorHex,
                    defaultColorForFolder(resolvedFolder, idx)
                )
                result.add(
                    LibraryTile(
                        folder = resolvedFolder,
                        label = cfg.label?.takeIf { it.isNotBlank() } ?: cfg.folder,
                        mode = mode,
                        sort = cfg.sort,
                        captionMode = captionMode,
                        colorInt = color,
                        iconKind = iconKindFor(resolvedFolder, mode),
                        speakMode = cfg.speak
                    )
                )
            }
        } else {
            // Classic 3 defaults always stay available when no config.json folders list is set.
            for (col in Collection.entries) {
                handledLower.add(col.folder.lowercase())
                result.add(defaultTileFor(col, globalPictureCaptionMode))
            }
        }

        // 2. Append any additional auto-detected SD card folders not already listed in config.json.
        val extra = discoveredFolders.entries
            .filter { !isIgnoredTopFolder(it.key) && it.key.lowercase() !in handledLower }
            .sortedWith { a, b -> MediaCatalog.compareNatural(a.key, b.key) }

        var colorIdx = result.size
        for ((folderName, detectedMode) in extra) {
            val mode = defaultModeForFolder(folderName, detectedMode)
            val captionMode = when (mode) {
                FolderMode.GALLERY -> globalPictureCaptionMode
                FolderMode.VIDEO, FolderMode.CHOICE -> PictureCaptionMode.TITLE
            }
            val color = defaultColorForFolder(folderName, colorIdx++)
            result.add(
                LibraryTile(
                    folder = folderName,
                    label = folderName,
                    mode = mode,
                    sort = FolderSortOrder.NAME,
                    captionMode = captionMode,
                    colorInt = color,
                    iconKind = iconKindFor(folderName, mode)
                )
            )
        }

        return result
    }
}
