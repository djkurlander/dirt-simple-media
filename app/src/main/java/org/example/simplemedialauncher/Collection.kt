package org.example.simplemedialauncher

enum class Collection(val folder: String, val label: Int, val color: Int) {
    MOVIES("Movies", R.string.movies, 0xFF175EA8.toInt()),
    PICTURES("Pictures", R.string.pictures, 0xFF286441.toInt()),
    YOUTUBE("YouTube", R.string.youtube, 0xFFAC303B.toInt());

    companion object {
        /** Only the agreed top-level card folders are eligible; never mix collections. */
        fun fromRelativePath(path: String): Collection? {
            if (path.startsWith('/') || path.split('/').any { it == ".." || it == "." }) return null
            return entries.firstOrNull { it.folder.equals(path.substringBefore('/'), ignoreCase = true) }
        }
    }
}
