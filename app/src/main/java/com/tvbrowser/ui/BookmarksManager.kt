package com.tvbrowser.ui

import android.content.Context
import android.content.SharedPreferences

/**
 * Represents a saved or pinned browser bookmark.
 */
data class Bookmark(
    val title: String,
    val url: String,
    val isPinned: Boolean = false
)

/**
 * Abstraction for bookmark persistence so [BookmarksManager] can be unit-tested without Android framework mocks.
 */
interface BookmarkStorage {
    fun loadRaw(): String?
    fun saveRaw(data: String)
}

/**
 * Default [SharedPreferences]-backed storage for user bookmarks.
 */
class SharedPreferencesBookmarkStorage(context: Context) : BookmarkStorage {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadRaw(): String? = prefs.getString(KEY_USER_BOOKMARKS, null)

    override fun saveRaw(data: String) {
        prefs.edit().putString(KEY_USER_BOOKMARKS, data).apply()
    }

    companion object {
        private const val PREFS_NAME = "tvbrowser_bookmarks"
        private const val KEY_USER_BOOKMARKS = "user_bookmarks_v1"
    }
}

/**
 * Manages pinned default bookmarks (Google, Wikipedia) and user-added bookmarks.
 */
class BookmarksManager(private val storage: BookmarkStorage) {

    constructor(context: Context) : this(SharedPreferencesBookmarkStorage(context))

    private val userBookmarks = mutableListOf<Bookmark>()

    init {
        loadUserBookmarks()
    }

    /**
     * Returns all bookmarks with pinned defaults first, followed by user-added bookmarks.
     */
    fun getBookmarks(): List<Bookmark> {
        return DEFAULT_BOOKMARKS + userBookmarks.toList()
    }

    /**
     * Adds or updates a user bookmark. Returns false if [url] is blank or matches a pinned default.
     */
    fun addBookmark(title: String, url: String): Boolean {
        val normalizedUrl = normalizeUrl(url)
        if (normalizedUrl.isBlank()) return false

        if (DEFAULT_BOOKMARKS.any { normalizeKey(it.url) == normalizeKey(normalizedUrl) }) {
            return false
        }

        val cleanTitle = title.trim().ifEmpty { normalizedUrl }
        val existingIndex = userBookmarks.indexOfFirst {
            normalizeKey(it.url) == normalizeKey(normalizedUrl)
        }
        val entry = Bookmark(title = cleanTitle, url = normalizedUrl, isPinned = false)
        if (existingIndex >= 0) {
            userBookmarks[existingIndex] = entry
        } else {
            userBookmarks.add(entry)
        }
        persistUserBookmarks()
        return true
    }

    /**
     * Removes a user bookmark by URL. Pinned default bookmarks cannot be removed.
     */
    fun removeBookmark(url: String): Boolean {
        val key = normalizeKey(normalizeUrl(url))
        if (key.isBlank()) return false
        if (DEFAULT_BOOKMARKS.any { normalizeKey(it.url) == key }) {
            return false
        }

        val removed = userBookmarks.removeAll { normalizeKey(it.url) == key }
        if (removed) {
            persistUserBookmarks()
        }
        return removed
    }

    fun isBookmarked(url: String): Boolean {
        val key = normalizeKey(normalizeUrl(url))
        if (key.isBlank()) return false
        return getBookmarks().any { normalizeKey(it.url) == key }
    }

    private fun loadUserBookmarks() {
        userBookmarks.clear()
        val raw = storage.loadRaw() ?: return
        val decoded = decodeBookmarks(raw).filter { candidate ->
            DEFAULT_BOOKMARKS.none { normalizeKey(it.url) == normalizeKey(candidate.url) }
        }
        userBookmarks.addAll(decoded)
    }

    private fun persistUserBookmarks() {
        storage.saveRaw(encodeBookmarks(userBookmarks))
    }

    companion object {
        val DEFAULT_BOOKMARKS: List<Bookmark> = listOf(
            Bookmark(title = "Google", url = "https://www.google.com", isPinned = true),
            Bookmark(title = "Wikipedia", url = "https://www.wikipedia.org", isPinned = true)
        )

        fun normalizeUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            return if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                trimmed
            } else {
                "https://$trimmed"
            }
        }

        private fun normalizeKey(url: String): String {
            return url.trim().trimEnd('/').lowercase()
        }

        internal fun encodeBookmarks(bookmarks: List<Bookmark>): String {
            return bookmarks.joinToString("\n") { b ->
                "${escapeField(b.title)}\t${escapeField(b.url)}"
            }
        }

        internal fun decodeBookmarks(raw: String): List<Bookmark> {
            if (raw.isBlank()) return emptyList()
            return raw.lineSequence()
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    val parts = line.split('\t')
                    if (parts.size < 2) return@mapNotNull null
                    val title = unescapeField(parts[0])
                    val url = normalizeUrl(unescapeField(parts[1]))
                    if (url.isBlank()) return@mapNotNull null
                    Bookmark(title = title.ifBlank { url }, url = url, isPinned = false)
                }
                .toList()
        }

        private fun escapeField(value: String): String {
            return value
                .replace("\\", "\\\\")
                .replace("\t", "\\t")
                .replace("\n", "\\n")
                .replace("\r", "")
        }

        private fun unescapeField(value: String): String {
            val sb = StringBuilder(value.length)
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c == '\\' && i + 1 < value.length) {
                    when (val next = value[i + 1]) {
                        '\\' -> sb.append('\\')
                        't' -> sb.append('\t')
                        'n' -> sb.append('\n')
                        else -> sb.append(next)
                    }
                    i += 2
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }
    }
}
