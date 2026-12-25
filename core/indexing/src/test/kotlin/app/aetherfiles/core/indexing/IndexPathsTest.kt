package app.aetherfiles.core.indexing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IndexPathsTest {

    @Test
    fun pathAndAncestors_listsNearestFirst() {
        assertEquals(
            listOf("/storage/emulated/0/a/b", "/storage/emulated/0/a", "/storage/emulated/0", "/storage/emulated", "/storage"),
            pathAndAncestors("/storage/emulated/0/a/b"),
        )
        assertEquals(listOf("/r/a", "/r"), pathAndAncestors("/r/a/"))
        assertTrue(pathAndAncestors("").isEmpty())
        assertTrue(pathAndAncestors("/").isEmpty())
    }

    @Test
    fun folderChain_stopsAtTheRoot() {
        assertEquals(listOf("/r/a/b", "/r/a", "/r"), folderChain("/r/a/b", "/r"))
        assertEquals(listOf("/r"), folderChain("/r", "/r"))
    }

    @Test
    fun folderChain_isEmptyOutsideTheRoot() {
        assertTrue(folderChain("/rx/a", "/r").isEmpty())
        assertTrue(folderChain("/other", "/r").isEmpty())
        assertTrue(folderChain("", "/r").isEmpty())
    }
}
