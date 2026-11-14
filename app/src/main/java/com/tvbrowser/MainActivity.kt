package com.tvbrowser

import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.tvbrowser.browser.BrowserWebView
import com.tvbrowser.browser.BrowserWebViewClient
import com.tvbrowser.browser.VideoWebChromeClient
import com.tvbrowser.cursor.CursorOverlayView
import com.tvbrowser.cursor.DpadCursorController
import com.tvbrowser.databinding.ActivityMainBinding
import com.tvbrowser.remote.LocalHttpServer
import com.tvbrowser.remote.QrInputDialog
import com.tvbrowser.ui.BookmarksDialog
import com.tvbrowser.ui.BookmarksManager
import com.tvbrowser.ui.ToolbarOverlayView
import com.tvbrowser.ui.UrlInputDialog

/**
 * Main entry point hosting the hardware-accelerated WebView, fullscreen video container,
 * D-pad virtual cursor overlay, auto-hiding TV toolbar, and local HTTP/QR input dialog.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var webView: BrowserWebView
    private lateinit var cursorOverlay: CursorOverlayView
    private lateinit var toolbar: ToolbarOverlayView
    private lateinit var videoChromeClient: VideoWebChromeClient
    private lateinit var webViewClient: BrowserWebViewClient
    private lateinit var cursorController: DpadCursorController
    private lateinit var bookmarksManager: BookmarksManager
    private lateinit var localHttpServer: LocalHttpServer

    private var bookmarksDialog: BookmarksDialog? = null
    private var qrInputDialog: QrInputDialog? = null
    private var urlInputDialog: UrlInputDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        initViews()
        initControllers()
        initLocalHttpServer()

        val initialUrl = bookmarksManager.getBookmarks().firstOrNull()?.url ?: "https://ub1818.com"
        webView.loadUrl(initialUrl)
        toolbar.show(requestFocus = false, autoHide = true)
    }

    private fun initViews() {
        val matchParent = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )

        webView = BrowserWebView(this)
        binding.webviewContainer.addView(webView, matchParent)

        cursorOverlay = CursorOverlayView(this)
        binding.cursorContainer.addView(cursorOverlay, matchParent)

        toolbar = ToolbarOverlayView(this)
        binding.toolbarContainer.addView(
            toolbar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun initControllers() {
        bookmarksManager = BookmarksManager(this)

        cursorController = DpadCursorController(
            targetView = webView,
            cursorOverlay = cursorOverlay,
            onModeChanged = { mode ->
                toolbar.setCursorMode(mode == DpadCursorController.NavigationMode.CURSOR)
            }
        )

        binding.webviewContainer.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            cursorController.setViewportSize(right - left, bottom - top)
        }

        videoChromeClient = VideoWebChromeClient(
            activity = this,
            fullscreenContainer = binding.fullscreenVideoContainer,
            onFullscreenChanged = { isFullscreen ->
                if (isFullscreen) {
                    toolbar.hide()
                    cursorController.release()
                    cursorOverlay.setCursorVisible(false)
                } else {
                    cursorOverlay.setCursorVisible(
                        cursorController.mode == DpadCursorController.NavigationMode.CURSOR
                    )
                    webView.requestFocus()
                }
            },
            onTitleChangedCallback = { title ->
                toolbar.updatePageInfo(title, webView.url.orEmpty())
            },
            webViewProvider = { webView },
            titleProvider = { webView.title }
        )

        webViewClient = BrowserWebViewClient(
            onPageStartedCallback = { url ->
                toolbar.updatePageInfo(webView.title.orEmpty(), url)
            },
            onPageFinishedCallback = { url, canGoBack, canGoForward ->
                toolbar.updatePageInfo(webView.title.orEmpty(), url)
                toolbar.updateNavigationState(canGoBack, canGoForward)
            }
        )

        webView.webChromeClient = videoChromeClient
        webView.webViewClient = webViewClient

        toolbar.setCursorMode(cursorController.mode == DpadCursorController.NavigationMode.CURSOR)
        toolbar.setDesktopUserAgent(webView.userAgentMode == BrowserWebView.UserAgentMode.DESKTOP)

        toolbar.listener = object : ToolbarOverlayView.Listener {
            override fun onBackClicked() {
                if (webView.canGoBack()) {
                    webView.goBack()
                }
            }

            override fun onForwardClicked() {
                if (webView.canGoForward()) {
                    webView.goForward()
                }
            }

            override fun onRefreshClicked() {
                webView.reload()
            }

            override fun onBookmarksClicked() {
                showBookmarksDialog()
            }

            override fun onUrlBarClicked() {
                showUrlInputDialog()
            }

            override fun onQrInputClicked() {
                showQrInputDialog()
            }

            override fun onCursorModeToggled() {
                cursorController.toggleMode()
            }

            override fun onUaToggled() {
                val nextMode = webView.toggleUserAgent(reloadPage = true)
                toolbar.setDesktopUserAgent(nextMode == BrowserWebView.UserAgentMode.DESKTOP)
            }

            override fun onVisibilityChanged(visible: Boolean) {
                if (visible) {
                    cursorController.release()
                } else if (!videoChromeClient.isInFullscreen()) {
                    webView.requestFocus()
                }
            }
        }
    }

    private fun initLocalHttpServer() {
        localHttpServer = LocalHttpServer(
            listener = object : LocalHttpServer.RemoteCommandListener {
                override fun onNavigate(input: String) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        qrInputDialog?.updateStatus("Loading: $input")
                        webView.loadInput(input)
                        qrInputDialog?.dismiss()
                        toolbar.hide()
                    }
                }

                override fun onAction(action: LocalHttpServer.RemoteAction) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        when (action) {
                            LocalHttpServer.RemoteAction.BACK -> {
                                if (webView.canGoBack()) webView.goBack()
                            }
                            LocalHttpServer.RemoteAction.FORWARD -> {
                                if (webView.canGoForward()) webView.goForward()
                            }
                            LocalHttpServer.RemoteAction.REFRESH -> webView.reload()
                            LocalHttpServer.RemoteAction.PLAY_PAUSE -> {
                                videoChromeClient.togglePlayPause(webView)
                            }
                        }
                    }
                }
            }
        )

        Thread({
            runCatching { localHttpServer.start() }
            if (isFinishing || isDestroyed) {
                localHttpServer.stop()
            }
        }, "tvbrowser-http-init").start()
    }

    private fun showBookmarksDialog() {
        bookmarksDialog?.dismiss()
        bookmarksDialog = BookmarksDialog(
            context = this,
            bookmarksManager = bookmarksManager,
            currentTitle = webView.title,
            currentUrl = webView.url,
            onBookmarkSelected = { bookmark ->
                webView.loadUrl(bookmark.url)
                toolbar.hide()
            }
        ).also { it.show() }
    }

    private fun showUrlInputDialog() {
        urlInputDialog?.dismiss()
        urlInputDialog = UrlInputDialog(
            context = this,
            initialUrl = webView.url,
            onSubmit = { input ->
                webView.loadInput(input)
                toolbar.hide()
            }
        ).also { it.show() }
    }

    private fun showQrInputDialog() {
        if (!localHttpServer.isRunning()) {
            Thread({
                val port = runCatching { localHttpServer.start() }.getOrDefault(-1)
                if (isFinishing || isDestroyed) {
                    localHttpServer.stop()
                    return@Thread
                }
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && port > 0) {
                        presentQrDialog()
                    }
                }
            }, "tvbrowser-http-start").start()
            return
        }
        presentQrDialog()
    }

    private fun presentQrDialog() {
        qrInputDialog?.dismiss()
        val serverUrl = localHttpServer.getServerUrl()
        qrInputDialog = QrInputDialog(this, serverUrl).also { it.show() }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (videoChromeClient.isInFullscreen()) {
            if (videoChromeClient.handleKeyEvent(event, webView)) {
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        if (event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_MENU ||
                event.keyCode == KeyEvent.KEYCODE_INFO ||
                event.keyCode == KeyEvent.KEYCODE_BOOKMARK)
        ) {
            toolbar.toggle(autoHide = true)
            return true
        }

        if (toolbar.isToolbarVisible()) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_BACK,
                    KeyEvent.KEYCODE_ESCAPE,
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        toolbar.hide()
                        return true
                    }
                }
            }
            return super.dispatchKeyEvent(event)
        }

        if (videoChromeClient.handleKeyEvent(event, webView)) {
            return true
        }

        if (cursorController.mode == DpadCursorController.NavigationMode.CURSOR) {
            if (event.action == KeyEvent.ACTION_DOWN &&
                event.repeatCount == 0 &&
                event.keyCode == KeyEvent.KEYCODE_DPAD_UP &&
                cursorOverlay.getCursorY() <= 2f &&
                !webView.canScrollVertically(-1)
            ) {
                toolbar.show(requestFocus = true, autoHide = true)
                return true
            }
            if (cursorController.handleKeyEvent(event)) {
                return true
            }
        }

        if (event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode == KeyEvent.KEYCODE_BACK &&
            event.repeatCount == 0 &&
            webView.canGoBack()
        ) {
            webView.goBack()
            return true
        }

        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        webView.resumeTimers()
    }

    override fun onPause() {
        cursorController.release()
        webView.onPause()
        webView.pauseTimers()
        super.onPause()
    }

    override fun onDestroy() {
        bookmarksDialog?.dismiss()
        bookmarksDialog = null
        qrInputDialog?.dismiss()
        qrInputDialog = null
        urlInputDialog?.dismiss()
        urlInputDialog = null
        localHttpServer.stop()
        cursorController.release()
        videoChromeClient.exitFullscreen()
        webView.destroySafely()
        super.onDestroy()
    }
}
