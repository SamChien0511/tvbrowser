package com.tvbrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarksManagerTest {

    private class InMemoryBookmarkStorage(initial: String? = null) : BookmarkStorage {
        var raw: String? = initial
        override fun loadRaw(): String? = raw
        override fun saveRaw(data: String) {
            raw = data
        }
    }

    @Test
    fun defaultPinnedBookmarksAreAlwaysPresent() {
        val manager = BookmarksManager(InMemoryBookmarkStorage())
        val bookmarks = manager.getBookmarks()

        assertEquals(2, bookmarks.size)
        assertEquals("https://www.google.com", bookmarks[0].url)
        assertTrue(bookmarks[0].isPinned)
        assertEquals("https://www.wikipedia.org", bookmarks[1].url)
        assertTrue(bookmarks[1].isPinned)
    }

    @Test
    fun addAndRemoveUserBookmarkPersistsAcrossInstances() {
        val storage = InMemoryBookmarkStorage()
        val manager1 = BookmarksManager(storage)

        assertTrue(manager1.addBookmark("Example\tSite", "example.com/watch"))
        assertTrue(manager1.isBookmarked("https://example.com/watch"))

        val manager2 = BookmarksManager(storage)
        val bookmarks = manager2.getBookmarks()
        assertEquals(3, bookmarks.size)
        assertEquals("Example\tSite", bookmarks[2].title)
        assertEquals("https://example.com/watch", bookmarks[2].url)
        assertFalse(bookmarks[2].isPinned)

        assertTrue(manager2.removeBookmark("https://example.com/watch"))
        assertFalse(manager2.isBookmarked("https://example.com/watch"))
        assertEquals(2, manager2.getBookmarks().size)
    }

    @Test
    fun pinnedDefaultsCannotBeRemovedOrDuplicated() {
        val manager = BookmarksManager(InMemoryBookmarkStorage())

        assertFalse(manager.removeBookmark("https://www.google.com"))
        assertFalse(manager.removeBookmark("https://www.wikipedia.org/"))
        assertFalse(manager.addBookmark("Duplicate", "https://www.google.com/"))
        assertEquals(2, manager.getBookmarks().size)
    }
}
