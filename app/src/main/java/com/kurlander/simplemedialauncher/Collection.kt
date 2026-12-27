package com.kurlander.simplemedialauncher

enum class Collection(val folder: String, val label: Int, val color: Int, val iconRes: Int) {
    MOVIES("Movies", R.string.movies, 0xFF175EA8.toInt(), R.drawable.ic_movies),
    PICTURES("Pictures", R.string.pictures, 0xFF286441.toInt(), R.drawable.ic_pictures),
    YOUTUBE("YouTube", R.string.youtube, 0xFFAC303B.toInt(), R.drawable.ic_youtube);

    companion object {
        /** Only the agreed top-level card folders are eligible; never mix collections. */
        fun fromRelativePath(path: String): Collection? {
            if (path.startsWith('/') || path.split('/').any { it == ".." || it == "." }) return null
            return entries.firstOrNull { it.folder.equals(path.substringBefore('/'), ignoreCase = true) }
        }
    }
}
