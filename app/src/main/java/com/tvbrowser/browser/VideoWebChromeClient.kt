package com.tvbrowser.browser

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.tvbrowser.ui.FullscreenPlayerOverlayView
import org.json.JSONObject

/**
 * Pure helper for mapping TV remote keys to video actions and generating `<video>` JS fallbacks.
 */
object VideoRemoteControl {
    enum class VideoAction {
        TOGGLE_PLAY_PAUSE,
        PLAY,
        PAUSE,
        SEEK_FORWARD,
        SEEK_BACKWARD,
        EXIT_FULLSCREEN,
        NONE
    }

    data class VideoState(
        val currentTime: Double,
        val duration: Double,
        val paused: Boolean,
        val playbackRate: Double,
        val bufferedEnd: Double
    )

    data class FullscreenTarget(
        val found: Boolean,
        val kind: String,
        val x: Double,
        val y: Double,
        val vw: Double,
        val vh: Double
    )

    const val DEFAULT_SEEK_SECONDS = 10
    val SPEED_OPTIONS = doubleArrayOf(1.0, 1.25, 1.5, 2.0, 0.75)

    fun nextPlaybackRate(currentRate: Double): Double {
        val idx = SPEED_OPTIONS.indexOfFirst { kotlin.math.abs(it - currentRate) < 0.05 }
        return if (idx == -1) SPEED_OPTIONS[0] else SPEED_OPTIONS[(idx + 1) % SPEED_OPTIONS.size]
    }

    fun mapKeyToAction(keyCode: Int, isInFullscreen: Boolean): VideoAction {
        return when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> VideoAction.TOGGLE_PLAY_PAUSE
            KeyEvent.KEYCODE_MEDIA_PLAY -> VideoAction.PLAY
            KeyEvent.KEYCODE_MEDIA_PAUSE -> VideoAction.PAUSE
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> VideoAction.SEEK_FORWARD
            KeyEvent.KEYCODE_MEDIA_REWIND -> VideoAction.SEEK_BACKWARD
            KeyEvent.KEYCODE_SPACE -> if (isInFullscreen) VideoAction.TOGGLE_PLAY_PAUSE else VideoAction.NONE
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (isInFullscreen) VideoAction.SEEK_FORWARD else VideoAction.NONE
            KeyEvent.KEYCODE_DPAD_LEFT -> if (isInFullscreen) VideoAction.SEEK_BACKWARD else VideoAction.NONE
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (isInFullscreen) VideoAction.EXIT_FULLSCREEN else VideoAction.NONE
            }
            else -> VideoAction.NONE
        }
    }

    private const val FIND_VIDEO_JS = """
        function findVideo(doc) {
            var videos = doc.querySelectorAll('video');
            if (videos.length > 0) {
                for (var i = 0; i < videos.length; i++) {
                    if (!videos[i].paused) return videos[i];
                }
                return videos[0];
            }
            var frames = doc.querySelectorAll('iframe');
            for (var j = 0; j < frames.length; j++) {
                try {
                    var inner = frames[j].contentDocument || frames[j].contentWindow.document;
                    if (inner) {
                        var found = findVideo(inner);
                        if (found) return found;
                    }
                } catch (e) {}
            }
            return null;
        }
    """

    fun buildPlayPauseScript(forcePlay: Boolean? = null): String {
        val actionExpr = when (forcePlay) {
            true -> "v.play();"
            false -> "v.pause();"
            null -> "if (v.paused) { v.play(); } else { v.pause(); }"
        }
        return """
            (function() {
                $FIND_VIDEO_JS
                var v = findVideo(document);
                if (v) { $actionExpr return true; }
                return false;
            })();
        """.trimIndent()
    }

    fun buildSeekScript(deltaSeconds: Int): String {
        return """
            (function() {
                $FIND_VIDEO_JS
                var v = findVideo(document);
                if (v && typeof v.currentTime === 'number') {
                    var maxT = (typeof v.duration === 'number' && !isNaN(v.duration) && v.duration > 0) ? v.duration : 1e9;
                    v.currentTime = Math.max(0, Math.min(maxT, v.currentTime + ($deltaSeconds)));
                }
            })();
        """.trimIndent()
    }

    fun buildSeekToScript(positionSeconds: Double): String {
        val clamped = positionSeconds.coerceAtLeast(0.0)
        return """
            (function() {
                $FIND_VIDEO_JS
                var v = findVideo(document);
                if (v && typeof v.currentTime === 'number') {
                    var maxT = (typeof v.duration === 'number' && !isNaN(v.duration) && v.duration > 0) ? v.duration : 1e9;
                    v.currentTime = Math.max(0, Math.min(maxT, $clamped));
                }
            })();
        """.trimIndent()
    }

    fun buildSetPlaybackRateScript(rate: Double): String {
        val safeRate = rate.coerceIn(0.25, 4.0)
        return """
            (function() {
                $FIND_VIDEO_JS
                var v = findVideo(document);
                if (v) { v.playbackRate = $safeRate; }
            })();
        """.trimIndent()
    }

    fun buildQueryStateScript(): String {
        return """
            (function() {
                $FIND_VIDEO_JS
                var v = findVideo(document);
                if (!v) return null;
                var cur = (typeof v.currentTime === 'number' && !isNaN(v.currentTime)) ? v.currentTime : 0;
                var dur = (typeof v.duration === 'number' && !isNaN(v.duration) && isFinite(v.duration)) ? v.duration : 0;
                var rate = (typeof v.playbackRate === 'number' && !isNaN(v.playbackRate)) ? v.playbackRate : 1;
                var bufEnd = 0;
                try {
                    if (v.buffered && v.buffered.length > 0) {
                        for (var i = 0; i < v.buffered.length; i++) {
                            if (v.buffered.start(i) <= cur && cur <= v.buffered.end(i)) {
                                bufEnd = v.buffered.end(i);
                                break;
                            }
                        }
                        if (bufEnd === 0) bufEnd = v.buffered.end(v.buffered.length - 1);
                    }
                } catch (e) {}
                return {
                    currentTime: cur,
                    duration: dur,
                    paused: !!v.paused,
                    playbackRate: rate,
                    bufferedEnd: bufEnd
                };
            })();
        """.trimIndent()
    }

    fun buildHideWebControlsScript(): String {
        return """
            (function() {
                function injectCss(doc) {
                    if (!doc || !doc.head || doc.getElementById('__tvb_hide_controls')) return;
                    var style = doc.createElement('style');
                    style.id = '__tvb_hide_controls';
                    style.textContent =
                        'video::-webkit-media-controls { display: none !important; } ' +
                        '.art-bottom, .art-controls, .art-mask, .dplayer-controller, .vjs-control-bar { opacity: 0 !important; pointer-events: none !important; }';
                    doc.head.appendChild(style);
                }
                injectCss(document);
                var frames = document.querySelectorAll('iframe');
                for (var j = 0; j < frames.length; j++) {
                    try {
                        var inner = frames[j].contentDocument || frames[j].contentWindow.document;
                        if (inner) injectCss(inner);
                    } catch (e) {}
                }
            })();
        """.trimIndent()
    }

    fun buildShowWebControlsScript(): String {
        return """
            (function() {
                function removeCss(doc) {
                    if (!doc) return;
                    var el = doc.getElementById('__tvb_hide_controls');
                    if (el && el.parentNode) el.parentNode.removeChild(el);
                }
                removeCss(document);
                var frames = document.querySelectorAll('iframe');
                for (var j = 0; j < frames.length; j++) {
                    try {
                        var inner = frames[j].contentDocument || frames[j].contentWindow.document;
                        if (inner) removeCss(inner);
                    } catch (e) {}
                }
            })();
        """.trimIndent()
    }

    fun buildFindFullscreenTargetScript(): String {
        return """
            (function() {
                var vw = window.innerWidth || document.documentElement.clientWidth || 0;
                var vh = window.innerHeight || document.documentElement.clientHeight || 0;
                var btnSelector = '.art-control-fullscreen:not(.art-control-fullscreenWeb), .art-icon-fullscreenOn, .dplayer-full-icon, .vjs-fullscreen-control, [aria-label*="fullscreen" i], [title*="全屏" i], [title*="全螢幕" i], [class*="fullscreen" i]';

                function isWebFullscreenBtn(el) {
                    var cls = (typeof el.className === 'string' ? el.className : '').toLowerCase();
                    var title = (el.getAttribute('title') || '').toLowerCase();
                    var label = (el.getAttribute('aria-label') || '').toLowerCase();
                    return cls.indexOf('fullscreenweb') !== -1 ||
                        cls.indexOf('web-full') !== -1 ||
                        cls.indexOf('webfull') !== -1 ||
                        cls.indexOf('full-in-icon') !== -1 ||
                        title.indexOf('網頁全屏') !== -1 ||
                        title.indexOf('网页全屏') !== -1 ||
                        label.indexOf('web fullscreen') !== -1;
                }

                function isVisible(el, rect) {
                    if (!rect || rect.width <= 0 || rect.height <= 0) return false;
                    if (isWebFullscreenBtn(el)) return false;
                    var st = window.getComputedStyle(el);
                    if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') <= 0) return false;
                    return true;
                }

                function searchDoc(doc, ox, oy) {
                    if (!doc) return null;
                    try {
                        var btns = doc.querySelectorAll(btnSelector);
                        for (var i = 0; i < btns.length; i++) {
                            var r = btns[i].getBoundingClientRect();
                            if (isVisible(btns[i], r)) {
                                return { found: true, kind: 'button', x: ox + r.left + r.width / 2, y: oy + r.top + r.height / 2, vw: vw, vh: vh };
                            }
                        }
                    } catch (e) {}
                    try {
                        var videos = doc.querySelectorAll('video');
                        for (var k = 0; k < videos.length; k++) {
                            var vr = videos[k].getBoundingClientRect();
                            if (vr && vr.width > 0 && vr.height > 0) {
                                return { found: true, kind: 'video', x: ox + vr.left + vr.width / 2, y: oy + vr.top + vr.height / 2, vw: vw, vh: vh };
                            }
                        }
                    } catch (e) {}
                    var frames = doc.querySelectorAll('iframe');
                    for (var j = 0; j < frames.length; j++) {
                        try {
                            var fr = frames[j].getBoundingClientRect();
                            var inner = frames[j].contentDocument || frames[j].contentWindow.document;
                            if (inner) {
                                var found = searchDoc(inner, ox + fr.left, oy + fr.top);
                                if (found) return found;
                            }
                        } catch (e) {}
                    }
                    return null;
                }

                return searchDoc(document, 0, 0) || { found: false, kind: '', x: 0, y: 0, vw: vw, vh: vh };
            })();
        """.trimIndent()
    }

    fun buildEnterFullscreenScript(): String {
        return """
            (function() {
                $FIND_VIDEO_JS
                var v = findVideo(document);
                if (!v) return false;
                try {
                    if (typeof v.requestFullscreen === 'function') { v.requestFullscreen(); return true; }
                } catch (e) {}
                try {
                    if (typeof v.webkitRequestFullscreen === 'function') { v.webkitRequestFullscreen(); return true; }
                } catch (e) {}
                try {
                    if (typeof v.webkitEnterFullscreen === 'function') { v.webkitEnterFullscreen(); return true; }
                } catch (e) {}
                return false;
            })();
        """.trimIndent()
    }

    fun buildReleaseMediaBuffersScript(): String {
        return """
            (function() {
                function releaseInDoc(doc) {
                    if (!doc) return;
                    var videos = doc.querySelectorAll('video');
                    for (var i = 0; i < videos.length; i++) {
                        try {
                            var v = videos[i];
                            v.pause();
                            if (v.src && v.src.indexOf('blob:') === 0) {
                                v.removeAttribute('src');
                                v.load();
                            }
                        } catch (e) {}
                    }
                }
                releaseInDoc(document);
                var frames = document.querySelectorAll('iframe');
                for (var j = 0; j < frames.length; j++) {
                    try {
                        var inner = frames[j].contentDocument || frames[j].contentWindow.document;
                        if (inner) releaseInDoc(inner);
                    } catch (e) {}
                }
            })();
        """.trimIndent()
    }

    fun buildPauseAndGetTimeScript(): String {
        return """
            (function() {
                $FIND_VIDEO_JS
                var v = findVideo(document);
                if (!v) return 0;
                var t = (typeof v.currentTime === 'number' && !isNaN(v.currentTime)) ? v.currentTime : 0;
                try { v.pause(); } catch (e) {}
                return t;
            })();
        """.trimIndent()
    }

    fun buildSyncTimeScript(positionSeconds: Double, resume: Boolean): String {
        val safeSec = positionSeconds.coerceAtLeast(0.0)
        val resumeExpr = if (resume) "try { v.play(); } catch (e) {}" else ""
        return """
            (function() {
                $FIND_VIDEO_JS
                var v = findVideo(document);
                if (!v) return;
                if (typeof v.currentTime === 'number') {
                    var maxT = (typeof v.duration === 'number' && !isNaN(v.duration) && v.duration > 0) ? v.duration : 1e9;
                    v.currentTime = Math.max(0, Math.min(maxT, $safeSec));
                }
                $resumeExpr
            })();
        """.trimIndent()
    }

    fun buildFindStreamUrlFallbackScript(): String {
        return """
            (function() {
                function isStreamUrl(u) {
                    if (!u || typeof u !== 'string') return false;
                    var l = u.toLowerCase();
                    if (l.indexOf('http://') !== 0 && l.indexOf('https://') !== 0) return false;
                    var p = l.split('?')[0].split('#')[0];
                    if (p.endsWith('.ts') || p.endsWith('.m4s') || p.endsWith('.js') || p.endsWith('.css')) return false;
                    return p.endsWith('.m3u8') || p.endsWith('.mp4') || l.indexOf('.m3u8') !== -1 || l.indexOf('.mp4') !== -1;
                }
                function searchWin(win) {
                    if (!win || !win.document) return null;
                    var doc = win.document;
                    var videos = doc.querySelectorAll('video');
                    for (var i = 0; i < videos.length; i++) {
                        if (isStreamUrl(videos[i].currentSrc)) return videos[i].currentSrc;
                        if (isStreamUrl(videos[i].src)) return videos[i].src;
                    }
                    try {
                        if (win.performance && typeof win.performance.getEntriesByType === 'function') {
                            var entries = win.performance.getEntriesByType('resource');
                            for (var k = entries.length - 1; k >= 0; k--) {
                                if (isStreamUrl(entries[k].name)) return entries[k].name;
                            }
                        }
                    } catch (e) {}
                    var frames = doc.querySelectorAll('iframe');
                    for (var j = 0; j < frames.length; j++) {
                        try {
                            var innerWin = frames[j].contentWindow;
                            if (innerWin) {
                                var found = searchWin(innerWin);
                                if (found) return found;
                            }
                        } catch (e) {}
                    }
                    return null;
                }
                return searchWin(window);
            })();
        """.trimIndent()
    }

    fun buildBlurActiveElementScript(): String =
        "(function(){try{if(document.activeElement&&typeof document.activeElement.blur==='function'){document.activeElement.blur();}}catch(e){}})();"

    fun parseFullscreenTargetJson(raw: String?): FullscreenTarget? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return try {
            val jsonStr = if (raw.startsWith("\"") && raw.endsWith("\"")) {
                JSONObject("{\"v\":$raw}").getString("v")
            } else {
                raw
            }
            val obj = JSONObject(jsonStr)
            FullscreenTarget(
                found = obj.optBoolean("found", false),
                kind = obj.optString("kind", ""),
                x = obj.optDouble("x", 0.0),
                y = obj.optDouble("y", 0.0),
                vw = obj.optDouble("vw", 0.0),
                vh = obj.optDouble("vh", 0.0)
            )
        } catch (_: Exception) {
            null
        }
    }

    fun parseVideoStateJson(raw: String?): VideoState? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return try {
            val jsonStr = if (raw.startsWith("\"") && raw.endsWith("\"")) {
                JSONObject("{\"v\":$raw}").getString("v")
            } else {
                raw
            }
            val obj = JSONObject(jsonStr)
            VideoState(
                currentTime = obj.optDouble("currentTime", 0.0),
                duration = obj.optDouble("duration", 0.0),
                paused = obj.optBoolean("paused", false),
                playbackRate = obj.optDouble("playbackRate", 1.0),
                bufferedEnd = obj.optDouble("bufferedEnd", 0.0)
            )
        } catch (_: Exception) {
            null
        }
    }

    fun buildAutoFullscreenScript(): String {
        return """
            (function() {
                if (window.__tvbAutoFsInstalled) return;
                window.__tvbAutoFsInstalled = true;

                function tryEnterFullscreen(v) {
                    if (!v || v.dataset.tvbAutoFsDone === '1') return;
                    if (document.fullscreenElement || document.webkitFullscreenElement) return;
                    if (v.paused || v.ended || v.readyState < 2) return;
                    v.dataset.tvbAutoFsDone = '1';
                    try {
                        if (typeof v.requestFullscreen === 'function') {
                            var p = v.requestFullscreen();
                            if (p && typeof p.catch === 'function') {
                                p.catch(function() {
                                    if (typeof v.webkitEnterFullscreen === 'function') {
                                        try { v.webkitEnterFullscreen(); } catch (e2) {}
                                    }
                                });
                            }
                            return;
                        }
                    } catch (e) {}
                    try {
                        if (typeof v.webkitRequestFullscreen === 'function') {
                            v.webkitRequestFullscreen();
                            return;
                        }
                    } catch (e) {}
                    try {
                        if (typeof v.webkitEnterFullscreen === 'function') {
                            v.webkitEnterFullscreen();
                        }
                    } catch (e) {}
                }

                function attachDoc(doc) {
                    if (!doc || doc.__tvbAutoFsAttached) return;
                    doc.__tvbAutoFsAttached = true;
                    doc.addEventListener('playing', function(ev) {
                        var target = ev && ev.target;
                        if (target && target.tagName === 'VIDEO') {
                            tryEnterFullscreen(target);
                        }
                    }, true);
                    var videos = doc.querySelectorAll('video');
                    for (var i = 0; i < videos.length; i++) {
                        if (!videos[i].paused && !videos[i].ended) {
                            tryEnterFullscreen(videos[i]);
                        }
                    }
                    var frames = doc.querySelectorAll('iframe');
                    for (var j = 0; j < frames.length; j++) {
                        try {
                            var inner = frames[j].contentDocument || frames[j].contentWindow.document;
                            if (inner) attachDoc(inner);
                        } catch (e) {}
                    }
                }

                attachDoc(document);
                document.addEventListener('load', function(ev) {
                    var t = ev && ev.target;
                    if (t && t.tagName === 'IFRAME') {
                        try {
                            var inner = t.contentDocument || t.contentWindow.document;
                            if (inner) attachDoc(inner);
                        } catch (e) {}
                    }
                }, true);
            })();
        """.trimIndent()
    }
}

/**
 * WebChromeClient supporting HTML5 fullscreen `<video>` CustomView playback on Android TV
 * with FLAG_KEEP_SCREEN_ON, immersive system bars, native TV FullscreenPlayerOverlayView OSD,
 * popup blocking, and remote-control helpers.
 */
class VideoWebChromeClient(
    private val activity: Activity,
    private val fullscreenContainer: FrameLayout,
    private val onFullscreenChanged: ((isFullscreen: Boolean) -> Unit)? = null,
    private val onProgressChangedCallback: ((progress: Int) -> Unit)? = null,
    private val onTitleChangedCallback: ((title: String) -> Unit)? = null,
    private val webViewProvider: (() -> WebView?)? = null,
    private val titleProvider: (() -> String?)? = null,
    private val onBeforeShowCustomView: (() -> Boolean)? = null
) : WebChromeClient() {

    private var customView: View? = null
    private var customViewCallback: CustomViewCallback? = null
    private var osdOverlay: FullscreenPlayerOverlayView? = null
    private var currentPlaybackRate: Double = 1.0

    private val pollHandler = Handler(Looper.getMainLooper())
    private var isPolling = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            val osd = osdOverlay
            val webView = webViewProvider?.invoke()
            if (!isInFullscreen() || osd == null || !osd.isOsdVisible() || webView == null) {
                isPolling = false
                return
            }
            queryAndUpdateOsd(webView)
            pollHandler.postDelayed(this, OSD_POLL_INTERVAL_MS)
        }
    }

    fun isInFullscreen(): Boolean = customView != null

    fun exitFullscreen(): Boolean {
        if (customView == null) return false
        onHideCustomView()
        return true
    }

    override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
        if (view == null) {
            callback?.onCustomViewHidden()
            return
        }
        if (customView != null) {
            callback?.onCustomViewHidden()
            return
        }
        if (onBeforeShowCustomView?.invoke() == true) {
            callback?.onCustomViewHidden()
            return
        }

        customView = view
        customViewCallback = callback
        currentPlaybackRate = 1.0

        fullscreenContainer.removeAllViews()
        fullscreenContainer.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val osd = FullscreenPlayerOverlayView(fullscreenContainer.context).apply {
            setTitle(titleProvider?.invoke())
            setDecoderToggleVisible(false)
            listener = object : FullscreenPlayerOverlayView.Listener {
                override fun onPlayPause() {
                    webViewProvider?.invoke()?.let {
                        togglePlayPause(it)
                        queryAndUpdateOsd(it)
                    }
                }

                override fun onSeekBy(deltaSeconds: Int) {
                    webViewProvider?.invoke()?.let {
                        seekBy(it, deltaSeconds)
                        queryAndUpdateOsd(it)
                    }
                }

                override fun onSeekTo(positionSeconds: Double) {
                    webViewProvider?.invoke()?.let {
                        seekTo(it, positionSeconds)
                        queryAndUpdateOsd(it)
                    }
                }

                override fun onCycleSpeed() {
                    webViewProvider?.invoke()?.let {
                        cycleSpeed(it)
                        queryAndUpdateOsd(it)
                    }
                }

                override fun onExitFullscreen() {
                    exitFullscreen()
                }
            }
        }
        osdOverlay = osd
        fullscreenContainer.addView(
            osd,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        fullscreenContainer.visibility = View.VISIBLE
        fullscreenContainer.requestFocus()

        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setImmersiveMode(enabled = true)
        onFullscreenChanged?.invoke(true)

        webViewProvider?.invoke()?.let { webView ->
            hideSoftKeyboard(webView)
            webView.evaluateJavascript(VideoRemoteControl.buildHideWebControlsScript(), null)
            showOsd(requestFocus = false, webView = webView)
        }
    }

    override fun onHideCustomView() {
        val current = customView ?: return
        stopOsdPolling()
        osdOverlay?.listener = null
        osdOverlay?.let { fullscreenContainer.removeView(it) }
        osdOverlay = null

        fullscreenContainer.removeView(current)
        fullscreenContainer.visibility = View.GONE
        customView = null

        customViewCallback?.onCustomViewHidden()
        customViewCallback = null

        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setImmersiveMode(enabled = false)
        webViewProvider?.invoke()?.evaluateJavascript(VideoRemoteControl.buildShowWebControlsScript(), null)
        onFullscreenChanged?.invoke(false)
    }

    override fun getDefaultVideoPoster(): Bitmap {
        return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    }

    override fun onCreateWindow(
        view: WebView?,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message?
    ): Boolean {
        return false
    }

    override fun onProgressChanged(view: WebView?, newProgress: Int) {
        super.onProgressChanged(view, newProgress)
        onProgressChangedCallback?.invoke(newProgress)
    }

    override fun onReceivedTitle(view: WebView?, title: String?) {
        super.onReceivedTitle(view, title)
        if (!title.isNullOrBlank()) {
            osdOverlay?.setTitle(title)
            onTitleChangedCallback?.invoke(title)
        }
    }

    /**
     * Handles TV remote media and fullscreen navigation keys.
     * Returns true if the event was consumed.
     */
    fun handleKeyEvent(event: KeyEvent, webView: WebView): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false

        if (isInFullscreen()) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                return exitFullscreen()
            }

            val osd = osdOverlay
            if (osd != null && osd.isOsdVisible()) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        togglePlayPause(webView)
                        queryAndUpdateOsd(webView)
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY -> {
                        setPlaying(webView, play = true)
                        queryAndUpdateOsd(webView)
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        setPlaying(webView, play = false)
                        queryAndUpdateOsd(webView)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (!osd.hasFocus()) {
                            osd.show(requestFocus = true, autoHide = true)
                            return true
                        }
                        osd.show(requestFocus = false, autoHide = true)
                        return false
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (!osd.hasFocus()) {
                            seekBy(webView, -VideoRemoteControl.DEFAULT_SEEK_SECONDS)
                            osd.show(requestFocus = false, autoHide = true)
                            queryAndUpdateOsd(webView)
                            return true
                        }
                        osd.show(requestFocus = false, autoHide = true)
                        return false
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (!osd.hasFocus()) {
                            seekBy(webView, VideoRemoteControl.DEFAULT_SEEK_SECONDS)
                            osd.show(requestFocus = false, autoHide = true)
                            queryAndUpdateOsd(webView)
                            return true
                        }
                        osd.show(requestFocus = false, autoHide = true)
                        return false
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER -> {
                        if (!osd.hasFocus()) {
                            togglePlayPause(webView)
                            osd.show(requestFocus = false, autoHide = true)
                            queryAndUpdateOsd(webView)
                            return true
                        }
                        osd.show(requestFocus = false, autoHide = true)
                        return false
                    }
                }
            } else {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                    KeyEvent.KEYCODE_SPACE -> {
                        togglePlayPause(webView)
                        showOsd(requestFocus = false, webView = webView)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        seekBy(webView, -VideoRemoteControl.DEFAULT_SEEK_SECONDS)
                        showOsd(requestFocus = false, webView = webView)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        seekBy(webView, VideoRemoteControl.DEFAULT_SEEK_SECONDS)
                        showOsd(requestFocus = false, webView = webView)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN,
                    KeyEvent.KEYCODE_MENU -> {
                        showOsd(requestFocus = true, webView = webView)
                        return true
                    }
                }
            }
        }

        return when (VideoRemoteControl.mapKeyToAction(event.keyCode, isInFullscreen())) {
            VideoRemoteControl.VideoAction.EXIT_FULLSCREEN -> exitFullscreen()
            VideoRemoteControl.VideoAction.TOGGLE_PLAY_PAUSE -> {
                togglePlayPause(webView)
                true
            }
            VideoRemoteControl.VideoAction.PLAY -> {
                setPlaying(webView, play = true)
                true
            }
            VideoRemoteControl.VideoAction.PAUSE -> {
                setPlaying(webView, play = false)
                true
            }
            VideoRemoteControl.VideoAction.SEEK_FORWARD -> {
                seekBy(webView, VideoRemoteControl.DEFAULT_SEEK_SECONDS)
                true
            }
            VideoRemoteControl.VideoAction.SEEK_BACKWARD -> {
                seekBy(webView, -VideoRemoteControl.DEFAULT_SEEK_SECONDS)
                true
            }
            VideoRemoteControl.VideoAction.NONE -> false
        }
    }

    fun togglePlayPause(webView: WebView) {
        webView.evaluateJavascript(VideoRemoteControl.buildPlayPauseScript(forcePlay = null)) { result ->
            if (result != "true") {
                dispatchMediaKeyFallback(webView, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            }
        }
    }

    fun setPlaying(webView: WebView, play: Boolean) {
        webView.evaluateJavascript(VideoRemoteControl.buildPlayPauseScript(forcePlay = play)) { result ->
            if (result != "true") {
                val keyCode = if (play) KeyEvent.KEYCODE_MEDIA_PLAY else KeyEvent.KEYCODE_MEDIA_PAUSE
                dispatchMediaKeyFallback(webView, keyCode)
            }
        }
    }

    fun seekBy(webView: WebView, deltaSeconds: Int) {
        webView.evaluateJavascript(VideoRemoteControl.buildSeekScript(deltaSeconds), null)
    }

    fun seekTo(webView: WebView, positionSeconds: Double) {
        webView.evaluateJavascript(VideoRemoteControl.buildSeekToScript(positionSeconds), null)
    }

    fun releaseWebVideoBuffers(webView: WebView) {
        webView.evaluateJavascript(VideoRemoteControl.buildReleaseMediaBuffersScript(), null)
    }

    fun pauseAndReadWebVideoTime(webView: WebView, callback: (Double) -> Unit) {
        webView.evaluateJavascript(VideoRemoteControl.buildPauseAndGetTimeScript()) { raw ->
            val sec = raw?.trim()?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
            callback(sec)
        }
    }

    fun syncWebVideoTime(webView: WebView, positionSeconds: Double, resume: Boolean = false) {
        webView.evaluateJavascript(VideoRemoteControl.buildSyncTimeScript(positionSeconds, resume), null)
    }

    fun findStreamUrlFallback(webView: WebView, callback: (String?) -> Unit) {
        webView.evaluateJavascript(VideoRemoteControl.buildFindStreamUrlFallbackScript()) { raw ->
            if (raw.isNullOrBlank() || raw == "null") {
                callback(null)
            } else {
                val unquoted = raw.trim().removeSurrounding("\"")
                callback(unquoted.takeIf { it.isNotBlank() && it != "null" })
            }
        }
    }

    fun cycleSpeed(webView: WebView): Double {
        currentPlaybackRate = VideoRemoteControl.nextPlaybackRate(currentPlaybackRate)
        webView.evaluateJavascript(VideoRemoteControl.buildSetPlaybackRateScript(currentPlaybackRate), null)
        return currentPlaybackRate
    }

    /**
     * Triggers fullscreen playback from a native toolbar action by locating the web player's
     * fullscreen button (or active `<video>`) and synthesizing a genuine user-gesture tap.
     */
    fun requestVideoFullscreen(webView: WebView, onNotFound: () -> Unit = {}) {
        if (isInFullscreen()) return
        hideSoftKeyboard(webView)
        webView.evaluateJavascript(VideoRemoteControl.buildBlurActiveElementScript(), null)
        webView.evaluateJavascript(VideoRemoteControl.buildFindFullscreenTargetScript()) { raw ->
            val target = VideoRemoteControl.parseFullscreenTargetJson(raw)
            if (target == null || !target.found || target.vw <= 0.0 || target.vh <= 0.0 ||
                webView.width <= 0 || webView.height <= 0
            ) {
                onNotFound()
                return@evaluateJavascript
            }

            val viewX = ((target.x / target.vw) * webView.width).toFloat()
                .coerceIn(1f, (webView.width - 1).toFloat())
            val viewY = ((target.y / target.vh) * webView.height).toFloat()
                .coerceIn(1f, (webView.height - 1).toFloat())

            val downTime = SystemClock.uptimeMillis()
            val downEvent = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, viewX, viewY, 0)
            downEvent.source = InputDevice.SOURCE_TOUCHSCREEN
            val upEvent = MotionEvent.obtain(downTime, downTime + 25L, MotionEvent.ACTION_UP, viewX, viewY, 0)
            upEvent.source = InputDevice.SOURCE_TOUCHSCREEN
            webView.dispatchTouchEvent(downEvent)
            webView.dispatchTouchEvent(upEvent)
            downEvent.recycle()
            upEvent.recycle()

            if (target.kind == "video") {
                webView.evaluateJavascript(VideoRemoteControl.buildEnterFullscreenScript(), null)
            } else {
                pollHandler.postDelayed({
                    if (!isInFullscreen()) {
                        webView.evaluateJavascript(VideoRemoteControl.buildEnterFullscreenScript(), null)
                    }
                }, 250L)
            }
        }
    }

    private fun showOsd(requestFocus: Boolean, webView: WebView) {
        val osd = osdOverlay ?: return
        osd.setTitle(titleProvider?.invoke())
        osd.show(requestFocus = requestFocus, autoHide = true)
        queryAndUpdateOsd(webView)
        startOsdPolling()
    }

    private fun startOsdPolling() {
        if (isPolling) return
        isPolling = true
        pollHandler.postDelayed(pollRunnable, OSD_POLL_INTERVAL_MS)
    }

    private fun stopOsdPolling() {
        isPolling = false
        pollHandler.removeCallbacks(pollRunnable)
    }

    private fun queryAndUpdateOsd(webView: WebView) {
        webView.evaluateJavascript(VideoRemoteControl.buildQueryStateScript()) { raw ->
            val state = VideoRemoteControl.parseVideoStateJson(raw) ?: return@evaluateJavascript
            currentPlaybackRate = state.playbackRate
            osdOverlay?.updateState(
                currentTimeSec = state.currentTime,
                durationSec = state.duration,
                bufferedSec = state.bufferedEnd,
                paused = state.paused,
                playbackRate = state.playbackRate
            )
        }
    }

    private fun dispatchMediaKeyFallback(webView: WebView, keyCode: Int) {
        val target: View = customView ?: webView
        target.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        target.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun hideSoftKeyboard(view: View) {
        val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun setImmersiveMode(enabled: Boolean) {
        val controller = WindowCompat.getInsetsController(activity.window, fullscreenContainer)
        if (enabled) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    companion object {
        private const val OSD_POLL_INTERVAL_MS = 1000L
    }
}
