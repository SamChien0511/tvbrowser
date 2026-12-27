package com.tvbrowser.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import com.tvbrowser.R
import com.tvbrowser.databinding.ViewToolbarBinding

/**
 * Compact, D-pad focusable top toolbar overlay for Android TV with auto-hide support.
 */
class ToolbarOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    interface Listener {
        fun onBackClicked()
        fun onForwardClicked()
        fun onRefreshClicked()
        fun onBookmarksClicked()
        fun onUrlBarClicked() {}
        fun onQrInputClicked()
        fun onCursorModeToggled()
        fun onUaToggled()
        fun onDecoderModeToggled() {}
        fun onFullscreenClicked() {}
        fun onVisibilityChanged(visible: Boolean) {}
    }

    private val binding: ViewToolbarBinding =
        ViewToolbarBinding.inflate(LayoutInflater.from(context), this, true)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var autoHideDelayMs: Long = DEFAULT_AUTO_HIDE_DELAY_MS
    private var autoHideEnabled: Boolean = true

    private val autoHideRunnable = Runnable {
        if (autoHideEnabled && isToolbarVisible()) {
            hide()
        }
    }

    var listener: Listener? = null

    private val focusButtons: List<View> by lazy {
        listOf(
            binding.btnBack,
            binding.btnForward,
            binding.btnRefresh,
            binding.btnBookmarks,
            binding.urlInfoContainer,
            binding.btnQrInput,
            binding.btnCursorMode,
            binding.btnUaToggle,
            binding.btnDecoderMode,
            binding.btnFullscreen
        )
    }

    init {
        visibility = View.GONE
        setupButtonListeners()
        updateNavigationState(canGoBack = false, canGoForward = false)
        setCursorMode(cursorEnabled = true)
        setDesktopUserAgent(isDesktop = true)
    }

    private fun setupButtonListeners() {
        val focusHighlightListener = OnFocusChangeListener { view, hasFocus ->
            if (hasFocus) {
                resetAutoHideTimer()
                view.animate().scaleX(1.06f).scaleY(1.06f).setDuration(100).start()
            } else {
                view.animate().scaleX(1.0f).scaleY(1.0f).setDuration(100).start()
            }
        }

        focusButtons.forEach { button ->
            button.onFocusChangeListener = focusHighlightListener
        }

        binding.btnBack.setOnClickListener {
            resetAutoHideTimer()
            listener?.onBackClicked()
        }
        binding.btnForward.setOnClickListener {
            resetAutoHideTimer()
            listener?.onForwardClicked()
        }
        binding.btnRefresh.setOnClickListener {
            resetAutoHideTimer()
            listener?.onRefreshClicked()
        }
        binding.btnBookmarks.setOnClickListener {
            resetAutoHideTimer()
            listener?.onBookmarksClicked()
        }
        binding.urlInfoContainer.setOnClickListener {
            resetAutoHideTimer()
            listener?.onUrlBarClicked()
        }
        binding.btnQrInput.setOnClickListener {
            resetAutoHideTimer()
            listener?.onQrInputClicked()
        }
        binding.btnCursorMode.setOnClickListener {
            resetAutoHideTimer()
            listener?.onCursorModeToggled()
        }
        binding.btnUaToggle.setOnClickListener {
            resetAutoHideTimer()
            listener?.onUaToggled()
        }
        binding.btnDecoderMode.setOnClickListener {
            resetAutoHideTimer()
            listener?.onDecoderModeToggled()
        }
        binding.btnFullscreen.setOnClickListener {
            hide()
            listener?.onFullscreenClicked()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isToolbarVisible()) {
            resetAutoHideTimer()
        }
        return super.dispatchKeyEvent(event)
    }

    fun show(requestFocus: Boolean = true, autoHide: Boolean = true) {
        autoHideEnabled = autoHide
        if (visibility != View.VISIBLE) {
            animate().cancel()
            alpha = 0f
            translationY = -height.toFloat().coerceAtLeast(-80f)
            visibility = View.VISIBLE
            animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(ANIM_DURATION_MS)
                .start()
            listener?.onVisibilityChanged(true)
        }

        if (requestFocus) {
            focusToolbar()
            post { focusToolbar() }
        }
        resetAutoHideTimer()
    }

    fun focusToolbar(): Boolean {
        val currentFocused = findFocus()
        if (currentFocused != null && currentFocused.isEnabled && currentFocused.isFocusable) {
            return true
        }
        val target = focusButtons.firstOrNull { it.isEnabled && it.isFocusable } ?: binding.btnBookmarks
        return target.requestFocus() || target.requestFocusFromTouch()
    }

    fun hide() {
        cancelAutoHideTimer()
        if (visibility != View.VISIBLE) return

        animate().cancel()
        val slideOffset = -height.toFloat().coerceAtLeast(-80f)
        animate()
            .alpha(0f)
            .translationY(slideOffset)
            .setDuration(ANIM_DURATION_MS)
            .withEndAction {
                visibility = View.GONE
                alpha = 1f
                translationY = 0f
                listener?.onVisibilityChanged(false)
            }
            .start()
    }

    fun toggle(autoHide: Boolean = true) {
        if (isToolbarVisible()) {
            hide()
        } else {
            show(requestFocus = true, autoHide = autoHide)
        }
    }

    fun setDecoderMode(isSoftware: Boolean) {
        binding.btnDecoderMode.text = if (isSoftware) "軟解" else "硬解"
        binding.btnDecoderMode.setTextColor(
            resources.getColor(
                if (isSoftware) R.color.tv_focus_ring else R.color.tv_text_primary,
                null
            )
        )
    }

    fun isToolbarVisible(): Boolean = visibility == View.VISIBLE

    fun setAutoHideDelayMs(delayMs: Long) {
        autoHideDelayMs = delayMs.coerceAtLeast(1000L)
        if (isToolbarVisible()) {
            resetAutoHideTimer()
        }
    }

    fun resetAutoHideTimer() {
        cancelAutoHideTimer()
        if (autoHideEnabled && isToolbarVisible()) {
            mainHandler.postDelayed(autoHideRunnable, autoHideDelayMs)
        }
    }

    fun cancelAutoHideTimer() {
        mainHandler.removeCallbacks(autoHideRunnable)
    }

    fun updateNavigationState(canGoBack: Boolean, canGoForward: Boolean) {
        binding.btnBack.isEnabled = canGoBack
        binding.btnBack.isFocusable = canGoBack
        binding.btnBack.alpha = if (canGoBack) 1.0f else 0.45f

        binding.btnForward.isEnabled = canGoForward
        binding.btnForward.isFocusable = canGoForward
        binding.btnForward.alpha = if (canGoForward) 1.0f else 0.45f
    }

    fun updatePageInfo(title: String?, url: String?) {
        binding.tvPageTitle.text = title?.takeIf { it.isNotBlank() } ?: "TVBrowser"
        binding.tvPageUrl.text = url?.takeIf { it.isNotBlank() } ?: ""
    }

    fun setCursorMode(cursorEnabled: Boolean) {
        binding.btnCursorMode.setImageResource(
            if (cursorEnabled) R.drawable.ic_cursor else R.drawable.ic_focus_mode
        )
        binding.btnCursorMode.isSelected = cursorEnabled
        binding.btnCursorMode.contentDescription = if (cursorEnabled) "Cursor: ON" else "Cursor: Focus"
    }

    fun setDesktopUserAgent(isDesktop: Boolean) {
        binding.btnUaToggle.setImageResource(
            if (isDesktop) R.drawable.ic_desktop else R.drawable.ic_tv
        )
        binding.btnUaToggle.isSelected = isDesktop
        binding.btnUaToggle.contentDescription = if (isDesktop) "UA: Desktop" else "UA: TV"
    }

    override fun onDetachedFromWindow() {
        cancelAutoHideTimer()
        animate().cancel()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val DEFAULT_AUTO_HIDE_DELAY_MS = 5000L
        private const val ANIM_DURATION_MS = 180L
    }
}
