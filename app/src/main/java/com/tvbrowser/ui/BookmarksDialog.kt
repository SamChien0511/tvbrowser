package com.tvbrowser.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import com.tvbrowser.databinding.DialogBookmarksBinding
import com.tvbrowser.databinding.ItemBookmarkBinding

/**
 * TV-friendly D-pad navigable dialog listing pinned and user bookmarks.
 */
class BookmarksDialog(
    context: Context,
    private val bookmarksManager: BookmarksManager,
    private val currentTitle: String?,
    private val currentUrl: String?,
    private val onBookmarkSelected: (Bookmark) -> Unit
) : Dialog(context) {

    private lateinit var binding: DialogBookmarksBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        binding = DialogBookmarksBinding.inflate(layoutInflater)
        setContentView(binding.root)

        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        setupHeaderActions()
        renderBookmarks()
    }

    private fun setupHeaderActions() {
        binding.btnClose.setOnClickListener { dismiss() }

        val validUrl = currentUrl?.takeIf {
            it.startsWith("http://", ignoreCase = true) ||
                it.startsWith("https://", ignoreCase = true)
        }
        val canBookmark = validUrl != null && !bookmarksManager.isBookmarked(validUrl)
        binding.btnAddCurrent.isEnabled = canBookmark
        binding.btnAddCurrent.alpha = if (canBookmark) 1.0f else 0.45f
        binding.btnAddCurrent.text = if (validUrl != null && bookmarksManager.isBookmarked(validUrl)) {
            "Bookmarked"
        } else {
            "+ Bookmark Current"
        }

        binding.btnAddCurrent.setOnClickListener {
            if (validUrl != null && bookmarksManager.addBookmark(currentTitle ?: validUrl, validUrl)) {
                setupHeaderActions()
                renderBookmarks()
            }
        }
    }

    private fun renderBookmarks() {
        binding.bookmarksListContainer.removeAllViews()
        val inflater = LayoutInflater.from(context)
        val bookmarks = bookmarksManager.getBookmarks()

        var firstItemView: View? = null
        bookmarks.forEach { bookmark ->
            val itemBinding = ItemBookmarkBinding.inflate(
                inflater,
                binding.bookmarksListContainer,
                false
            )
            itemBinding.tvBookmarkTitle.text = bookmark.title
            itemBinding.tvBookmarkUrl.text = bookmark.url
            itemBinding.tvPinnedBadge.visibility = if (bookmark.isPinned) View.VISIBLE else View.GONE

            itemBinding.bookmarkItemButton.setOnClickListener {
                onBookmarkSelected(bookmark)
                dismiss()
            }

            if (!bookmark.isPinned) {
                itemBinding.btnRemoveBookmark.visibility = View.VISIBLE
                itemBinding.bookmarkItemButton.nextFocusRightId = itemBinding.btnRemoveBookmark.id
                itemBinding.btnRemoveBookmark.nextFocusLeftId = itemBinding.bookmarkItemButton.id
                itemBinding.btnRemoveBookmark.setOnClickListener {
                    bookmarksManager.removeBookmark(bookmark.url)
                    setupHeaderActions()
                    renderBookmarks()
                }
            } else {
                itemBinding.btnRemoveBookmark.visibility = View.GONE
            }

            if (firstItemView == null) {
                firstItemView = itemBinding.bookmarkItemButton
            }
            binding.bookmarksListContainer.addView(itemBinding.root)
        }

        firstItemView?.post { firstItemView?.requestFocus() } ?: binding.btnClose.requestFocus()
    }
}
