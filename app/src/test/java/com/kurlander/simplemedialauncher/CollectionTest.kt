package com.kurlander.simplemedialauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CollectionTest {
    @Test fun nestedVideosStayInTheirOwnCollection() {
        assertEquals(Collection.MOVIES, Collection.fromRelativePath("Movies/Family/"))
        assertEquals(Collection.YOUTUBE, Collection.fromRelativePath("YouTube/Family/"))
        assertEquals(Collection.PICTURES, Collection.fromRelativePath("pictures/Trips/"))
    }
    @Test fun unrelatedOrMalformedPathsAreExcluded() {
        listOf("", "DCIM/", "Screenshots/", "Download/Movies/", "Movies2/", "/Movies/", "Movies/../YouTube/")
            .forEach { assertNull(it, Collection.fromRelativePath(it)) }
    }
}
