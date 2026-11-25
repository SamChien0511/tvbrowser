package com.tvbrowser.browser

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView

/**
 * Hardware-accelerated WebView tuned for Android TV video playback (e.g., ub1818.com, www.kubb.tv)
 * with Desktop/TV User-Agent toggling and leak-safe teardown.
 */
class BrowserWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.webViewStyle
) : WebView(context, attrs, defStyleAttr) {

    enum class UserAgentMode {
        DESKTOP,
        TV
    }

    var userAgentMode: UserAgentMode = UserAgentMode.DESKTOP
        private set

    /** When true (e.g. during fullscreen video playback), suppresses IME/InputConnection creation. */
    var suppressIme: Boolean = false

    override fun onCheckIsTextEditor(): Boolean {
        return if (suppressIme) false else super.onCheckIsTextEditor()
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        return if (suppressIme) null else super.onCreateInputConnection(outAttrs)
    }

    init {
        configureLayerAndFocus()
        configureWebSettings()
        configureCookies()
        applyUserAgent(userAgentMode)
    }

    private fun configureLayerAndFocus() {
        // Use LAYER_TYPE_NONE so WebView uses native GPU Surface compositing without
        // allocating an extra full-screen offscreen FBO texture on low-RAM TV devices.
        setLayerType(View.LAYER_TYPE_NONE, null)
        // Keep the active WebView renderer at foreground priority on low-memory Android TVs.
        setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        isFocusable = true
        isFocusableInTouchMode = true
        isHorizontalScrollBarEnabled = false
        isVerticalScrollBarEnabled = true
        scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebSettings() {
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = false
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            cacheMode = WebSettings.LOAD_DEFAULT
            layoutAlgorithm = WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING
        }
    }

    private fun configureCookies() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(this, true)
    }

    fun setUserAgentMode(mode: UserAgentMode, reloadPage: Boolean = true) {
        if (userAgentMode == mode) return
        userAgentMode = mode
        applyUserAgent(mode)
        if (reloadPage && !url.isNullOrBlank()) {
            reload()
        }
    }

    fun toggleUserAgent(reloadPage: Boolean = true): UserAgentMode {
        val next = if (userAgentMode == UserAgentMode.DESKTOP) {
            UserAgentMode.TV
        } else {
            UserAgentMode.DESKTOP
        }
        setUserAgentMode(next, reloadPage)
        return next
    }

    fun loadInput(rawInput: String) {
        loadUrl(UrlNormalizer.normalize(rawInput))
    }

    fun destroySafely() {
        stopLoading()
        loadUrl("about:blank")
        clearHistory()
        removeAllViews()
        (parent as? ViewGroup)?.removeView(this)
        destroy()
    }

    private fun applyUserAgent(mode: UserAgentMode) {
        settings.userAgentString = userAgentFor(mode)
    }

    companion object {
        const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        const val TV_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Android TV) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        fun userAgentFor(mode: UserAgentMode): String {
            return when (mode) {
                UserAgentMode.DESKTOP -> DESKTOP_USER_AGENT
                UserAgentMode.TV -> TV_USER_AGENT
            }
        }
    }
}
