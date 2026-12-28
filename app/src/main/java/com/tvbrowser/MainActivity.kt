package com.tvbrowser

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.tvbrowser.auth.CredentialStore
import com.tvbrowser.auth.PasswordAutofillScript
import com.tvbrowser.auth.PasswordBridge
import com.tvbrowser.browser.AdBlockGuard
import com.tvbrowser.browser.BrowserWebView
import com.tvbrowser.browser.BrowserWebViewClient
import com.tvbrowser.browser.CapturedStream
import com.tvbrowser.browser.StreamSniffer
import com.tvbrowser.browser.VideoRemoteControl
import com.tvbrowser.browser.VideoWebChromeClient
import com.tvbrowser.cursor.CursorOverlayView
import com.tvbrowser.cursor.DpadCursorController
import com.tvbrowser.databinding.ActivityMainBinding
import com.tvbrowser.player.NativeVideoPlayerView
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
    private lateinit var credentialStore: CredentialStore
    private lateinit var passwordBridge: PasswordBridge
    private lateinit var localHttpServer: LocalHttpServer

    private var bookmarksDialog: BookmarksDialog? = null
    private var qrInputDialog: QrInputDialog? = null
    private var urlInputDialog: UrlInputDialog? = null
    private var savePasswordDialog: AlertDialog? = null
    private var nativePlayerView: NativeVideoPlayerView? = null
    private var isEnteringFullscreen: Boolean = false
    private var pendingRendererRecovery: Boolean = false
    private var isWebViewDetached: Boolean = false
    private var lastUrl: String = "https://www.google.com"
    private var persistedLastUrl: String? = null
    private var lastRendererCrashMs: Long = 0L
    private var lastAutofillToastMs: Long = 0L
    private var preferSoftwareDecoder: Boolean = false

    private val appPrefs by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        initViews()
        initControllers()
        initLocalHttpServer()

        preferSoftwareDecoder = appPrefs.getBoolean(KEY_PREFER_SOFTWARE_DECODER, false)
        toolbar.setDecoderMode(preferSoftwareDecoder)

        val savedLastUrl = appPrefs.getString(KEY_LAST_VISITED_URL, null)
        val initialUrl = if (LastUrlHelper.isRestorableUrl(savedLastUrl)) {
            val clean = savedLastUrl!!.trim()
            persistedLastUrl = clean
            clean
        } else {
            bookmarksManager.getBookmarks().firstOrNull()?.url ?: "https://www.google.com"
        }
        lastUrl = initialUrl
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
        credentialStore = CredentialStore(this)
        passwordBridge = PasswordBridge(
            onCredentialsSubmitted = { _, username, password ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && !isWebViewDetached) {
                        val authoritativeHost = AdBlockGuard.extractHost(webView.url.orEmpty())
                        if (!authoritativeHost.isNullOrBlank() &&
                            credentialStore.hasDifferentCredential(authoritativeHost, username, password)
                        ) {
                            showSavePasswordDialog(authoritativeHost, username, password)
                        }
                    }
                }
            },
            onAutofillApplied = {
                runOnUiThread {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (!isFinishing && !isDestroyed && (now - lastAutofillToastMs) > 2_000L) {
                        lastAutofillToastMs = now
                        Toast.makeText(this, "已自動帶入密碼", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )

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
                    webView.suppressIme = true
                    webView.clearFocus()
                    hideSoftKeyboard()
                    webView.visibility = View.INVISIBLE
                } else {
                    webView.suppressIme = false
                    webView.visibility = View.VISIBLE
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
            titleProvider = { webView.title },
            onBeforeShowCustomView = {
                val stream = webViewClient.latestStream
                if (stream != null) {
                    launchNativePlayer(stream, fallbackToWebFullscreen = false)
                    true
                } else {
                    false
                }
            }
        )

        webViewClient = BrowserWebViewClient(
            onPageStartedCallback = { url ->
                if (LastUrlHelper.isRestorableUrl(url)) {
                    lastUrl = url
                    persistLastUrl(url)
                }
                toolbar.updatePageInfo(webView.title.orEmpty(), url)
            },
            onPageFinishedCallback = { url, canGoBack, canGoForward ->
                if (LastUrlHelper.isRestorableUrl(url)) {
                    lastUrl = url
                    persistLastUrl(url)
                }
                toolbar.updatePageInfo(webView.title.orEmpty(), url)
                toolbar.updateNavigationState(canGoBack, canGoForward)
                if (!isWebViewDetached) {
                    webView.evaluateJavascript(PasswordAutofillScript.buildCaptureScript(), null)
                    val host = AdBlockGuard.extractHost(url)
                    if (!host.isNullOrBlank()) {
                        val saved = credentialStore.getCredential(host)
                        if (saved != null) {
                            webView.evaluateJavascript(
                                PasswordAutofillScript.buildAutofillScript(saved.username, saved.password),
                                null
                            )
                        }
                    }
                }
            },
            onRenderProcessGoneCallback = {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        recoverFromRendererCrash()
                    }
                }
            }
        )

        webView.webChromeClient = videoChromeClient
        webView.webViewClient = webViewClient
        webView.addJavascriptInterface(passwordBridge, PasswordAutofillScript.BRIDGE_NAME)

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

            override fun onDecoderModeToggled() {
                setPreferSoftwareDecoder(!preferSoftwareDecoder)
                val label = if (preferSoftwareDecoder) {
                    "已切換為軟解（相容性優先，下次播放生效）"
                } else {
                    "已切換為硬解（效能優先，下次播放生效）"
                }
                Toast.makeText(this@MainActivity, label, Toast.LENGTH_SHORT).show()
            }

            override fun onFullscreenClicked() {
                isEnteringFullscreen = true
                webView.clearFocus()
                hideSoftKeyboard()
                val stream = webViewClient.latestStream
                if (stream != null) {
                    launchNativePlayer(stream, fallbackToWebFullscreen = true)
                } else {
                    videoChromeClient.findStreamUrlFallback(webView) { fallbackUrl ->
                        if (isFinishing || isDestroyed) return@findStreamUrlFallback
                        if (fallbackUrl != null && StreamSniffer.isPlayableStreamUrl(fallbackUrl)) {
                            val headers = LinkedHashMap<String, String>(3)
                            headers["User-Agent"] = webView.settings.userAgentString
                            webView.url?.takeIf { it.isNotBlank() }?.let { headers["Referer"] = it }
                            runCatching { CookieManager.getInstance().getCookie(fallbackUrl) }
                                .getOrNull()?.takeIf { it.isNotBlank() }?.let { headers["Cookie"] = it }
                            launchNativePlayer(
                                CapturedStream(fallbackUrl, headers),
                                fallbackToWebFullscreen = true
                            )
                        } else {
                            isEnteringFullscreen = false
                            videoChromeClient.requestVideoFullscreen(webView) {
                                Toast.makeText(
                                    this@MainActivity,
                                    R.string.msg_no_fullscreen_video,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }
            }

            override fun onVisibilityChanged(visible: Boolean) {
                if (visible) {
                    cursorController.release()
                } else if (!isEnteringFullscreen &&
                    !videoChromeClient.isInFullscreen() &&
                    nativePlayerView?.isPlayingActive() != true
                ) {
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

                override fun onTypeText(text: String) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed || isWebViewDetached) return@runOnUiThread
                        qrInputDialog?.updateStatus("Typing into TV input...")
                        qrInputDialog?.dismiss()
                        toolbar.hide()
                        webView.requestFocus()
                        webView.evaluateJavascript(WebInputInjector.buildFocusInputScript(text)) { result ->
                            val clean = result?.trim()?.removeSurrounding("\"")
                            val msg = if (clean == "ok") {
                                "已將文字填入電視焦點輸入框"
                            } else {
                                "找不到焦點輸入框，請先點選網頁上的輸入欄位"
                            }
                            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                        }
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

    private fun showSavePasswordDialog(host: String, username: String, password: String) {
        savePasswordDialog?.dismiss()
        val dialog = AlertDialog.Builder(this)
            .setTitle("記住密碼")
            .setMessage("記住此網站的登入密碼？\n($host)")
            .setPositiveButton("記住") { _, _ ->
                credentialStore.saveCredential(host, username, password)
            }
            .setNegativeButton("這次不要", null)
            .create()
        savePasswordDialog = dialog
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
    }

    private fun presentQrDialog() {
        qrInputDialog?.dismiss()
        val serverUrl = localHttpServer.getServerUrl()
        qrInputDialog = QrInputDialog(this, serverUrl).also { it.show() }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (nativePlayerView?.isPlayingActive() == true) {
            if (nativePlayerView?.handleKeyEvent(event) == true) {
                return true
            }
            return super.dispatchKeyEvent(event)
        }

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
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER -> {
                        if (!toolbar.hasFocus()) {
                            toolbar.focusToolbar()
                            if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                                event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                            ) {
                                return true
                            }
                        }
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

    private fun launchNativePlayer(stream: CapturedStream, fallbackToWebFullscreen: Boolean) {
        if (nativePlayerView?.isPlayingActive() == true) {
            isEnteringFullscreen = false
            return
        }
        isEnteringFullscreen = true
        webView.suppressIme = true
        webView.clearFocus()
        hideSoftKeyboard()
        videoChromeClient.pauseAndReadWebVideoTime(webView) { startSec ->
            isEnteringFullscreen = false
            if (isFinishing || isDestroyed) return@pauseAndReadWebVideoTime
            toolbar.hide()
            cursorController.release()
            cursorOverlay.setCursorVisible(false)

            val player = nativePlayerView ?: NativeVideoPlayerView(this).also { nativePlayerView = it }
            binding.fullscreenVideoContainer.removeAllViews()
            binding.fullscreenVideoContainer.addView(
                player,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            binding.fullscreenVideoContainer.visibility = View.VISIBLE
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_WAIVED, true)
            webView.visibility = View.GONE
            player.requestFocus()
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            setNativeImmersiveMode(enabled = true)

            videoChromeClient.releaseWebVideoBuffers(webView)
            webView.clearCache(false)
            webView.onPause()
            webView.pauseTimers()

            player.play(
                url = stream.url,
                headers = stream.headers,
                title = webView.title,
                startPositionSec = startSec,
                useSoftwareDecoder = preferSoftwareDecoder,
                onDecoderModeChanged = { isSoftware ->
                    setPreferSoftwareDecoder(isSoftware)
                },
                onExit = { lastPosSec ->
                    exitNativePlayer(lastPosSec, resumeWebVideo = false)
                },
                onError = { err ->
                    Log.w("TVBrowser", "Native player error", err)
                    exitNativePlayer(startSec, resumeWebVideo = false)
                    val msg = if (err is androidx.media3.common.PlaybackException) {
                        "播放失敗 (${err.errorCode})：${err.errorCodeName}"
                    } else {
                        "串流無法載入，請稍候重試"
                    }
                    Toast.makeText(
                        this@MainActivity,
                        msg,
                        Toast.LENGTH_LONG
                    ).show()
                }
            )
        }
    }

    private fun exitNativePlayer(lastPosSec: Double, resumeWebVideo: Boolean) {
        isEnteringFullscreen = false
        nativePlayerView?.releasePlayer()
        binding.fullscreenVideoContainer.removeAllViews()
        binding.fullscreenVideoContainer.visibility = View.GONE
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setNativeImmersiveMode(enabled = false)

        if (pendingRendererRecovery || isWebViewDetached) {
            pendingRendererRecovery = false
            recreateWebView()
            webView.loadUrl(lastUrl)
        } else {
            webView.suppressIme = false
            webView.visibility = View.VISIBLE
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            webView.onResume()
            webView.resumeTimers()
            videoChromeClient.syncWebVideoTime(webView, lastPosSec, resume = resumeWebVideo)
        }

        cursorOverlay.setCursorVisible(
            cursorController.mode == DpadCursorController.NavigationMode.CURSOR
        )
        webView.requestFocus()
    }

    private fun hideSoftKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(window.decorView.windowToken, 0)
        webView.evaluateJavascript(VideoRemoteControl.buildBlurActiveElementScript(), null)
    }

    private fun setNativeImmersiveMode(enabled: Boolean) {
        val controller = WindowCompat.getInsetsController(window, binding.fullscreenVideoContainer)
        if (enabled) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun recoverFromRendererCrash() {
        if (nativePlayerView?.isPlayingActive() == true) {
            // LMK reclaimed background WebView renderer while ExoPlayer is playing:
            // free the dead WebView without interrupting fullscreen playback, and recover on exit.
            cursorController.release()
            binding.webviewContainer.removeAllViews()
            if (!isWebViewDetached) {
                runCatching { webView.destroy() }
                isWebViewDetached = true
            }
            pendingRendererRecovery = true
            return
        }

        val now = android.os.SystemClock.uptimeMillis()
        val rapidCrash = (now - lastRendererCrashMs) < 10_000L
        lastRendererCrashMs = now

        videoChromeClient.exitFullscreen()
        cursorController.release()
        binding.webviewContainer.removeAllViews()
        if (!isWebViewDetached) {
            runCatching { webView.destroy() }
            isWebViewDetached = true
        }

        recreateWebView()
        if (rapidCrash) {
            Toast.makeText(this, "Low memory: please reopen page from Bookmarks", Toast.LENGTH_LONG).show()
            toolbar.show(requestFocus = true, autoHide = false)
        } else {
            Toast.makeText(this, "WebView recovered from low memory", Toast.LENGTH_SHORT).show()
            webView.loadUrl(lastUrl)
        }
    }

    private fun recreateWebView() {
        val matchParent = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        webView = BrowserWebView(this)
        isWebViewDetached = false
        binding.webviewContainer.addView(webView, matchParent)

        val currentMode = cursorController.mode
        cursorController = DpadCursorController(
            targetView = webView,
            cursorOverlay = cursorOverlay,
            onModeChanged = { mode ->
                toolbar.setCursorMode(mode == DpadCursorController.NavigationMode.CURSOR)
            }
        )
        cursorController.setViewportSize(
            binding.webviewContainer.width,
            binding.webviewContainer.height
        )
        cursorController.setMode(currentMode)

        webView.webChromeClient = videoChromeClient
        webView.webViewClient = webViewClient
        webView.addJavascriptInterface(passwordBridge, PasswordAutofillScript.BRIDGE_NAME)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW &&
            ::webView.isInitialized &&
            !isWebViewDetached
        ) {
            webView.clearCache(false)
        }
    }

    override fun onResume() {
        super.onResume()
        if (nativePlayerView?.isPlayingActive() != true && !isWebViewDetached) {
            webView.onResume()
            webView.resumeTimers()
        }
    }

    private fun setPreferSoftwareDecoder(isSoftware: Boolean) {
        preferSoftwareDecoder = isSoftware
        appPrefs.edit().putBoolean(KEY_PREFER_SOFTWARE_DECODER, isSoftware).apply()
        toolbar.setDecoderMode(isSoftware)
    }

    private fun persistLastUrl(url: String?) {
        val trimmed = url?.trim()
        if (!LastUrlHelper.isRestorableUrl(trimmed)) return
        if (trimmed == persistedLastUrl) return
        persistedLastUrl = trimmed
        appPrefs.edit().putString(KEY_LAST_VISITED_URL, trimmed).apply()
    }

    override fun onPause() {
        cursorController.release()
        persistLastUrl(lastUrl)
        if (nativePlayerView?.isPlayingActive() == true) {
            val pos = nativePlayerView?.releasePlayer() ?: 0.0
            exitNativePlayer(pos, resumeWebVideo = false)
        }
        if (!isWebViewDetached) {
            videoChromeClient.releaseWebVideoBuffers(webView)
            webView.clearCache(false)
            webView.onPause()
            webView.pauseTimers()
        }
        super.onPause()
    }

    override fun onDestroy() {
        bookmarksDialog?.dismiss()
        bookmarksDialog = null
        qrInputDialog?.dismiss()
        qrInputDialog = null
        urlInputDialog?.dismiss()
        urlInputDialog = null
        savePasswordDialog?.dismiss()
        savePasswordDialog = null
        localHttpServer.stop()
        cursorController.release()
        nativePlayerView?.releasePlayer()
        nativePlayerView = null
        videoChromeClient.exitFullscreen()
        if (!isWebViewDetached) {
            webView.destroySafely()
            isWebViewDetached = true
        }
        super.onDestroy()
    }

    companion object {
        private const val PREFS_NAME = "tvbrowser_prefs"
        private const val KEY_LAST_VISITED_URL = "last_visited_url"
        private const val KEY_PREFER_SOFTWARE_DECODER = "prefer_software_decoder"
    }
}

object LastUrlHelper {
    fun isRestorableUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        val lower = trimmed.lowercase(java.util.Locale.US)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return false
        }
        val minLen = if (lower.startsWith("https://")) 8 else 7
        return trimmed.length > minLen
    }
}

object WebInputInjector {
    fun buildFocusInputScript(text: String): String {
        val escaped = PasswordAutofillScript.escapeJsString(text)
        return """
            (function() {
                var doc = document;
                var el = doc.activeElement;
                while (el && el.tagName && el.tagName.toLowerCase() === 'iframe') {
                    try {
                        var innerDoc = el.contentDocument || (el.contentWindow && el.contentWindow.document);
                        if (!innerDoc || !innerDoc.activeElement) break;
                        doc = innerDoc;
                        el = innerDoc.activeElement;
                    } catch (e) {
                        break;
                    }
                }
                if (!el) return 'no_focus';
                var tag = (el.tagName || '').toLowerCase();
                var textVal = '$escaped';
                if (tag === 'input' || tag === 'textarea') {
                    var type = (el.type || 'text').toLowerCase();
                    if (tag === 'input' && (type === 'button' || type === 'submit' || type === 'checkbox' || type === 'radio' || type === 'hidden' || type === 'file')) {
                        return 'no_focus';
                    }
                    var proto = tag === 'textarea'
                        ? window.HTMLTextAreaElement && window.HTMLTextAreaElement.prototype
                        : window.HTMLInputElement && window.HTMLInputElement.prototype;
                    var desc = proto && Object.getOwnPropertyDescriptor(proto, 'value');
                    if (desc && desc.set) {
                        desc.set.call(el, textVal);
                    } else {
                        el.value = textVal;
                    }
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                    return 'ok';
                }
                if (el.isContentEditable) {
                    el.textContent = textVal;
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    return 'ok';
                }
                return 'no_focus';
            })();
        """.trimIndent()
    }
}
