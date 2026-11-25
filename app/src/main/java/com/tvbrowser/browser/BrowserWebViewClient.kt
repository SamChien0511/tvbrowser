package com.tvbrowser.browser

import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.util.Log
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Normalizes user-entered text (from QR phone input or address bar) into a loadable URL
 * or search engine query.
 */
object UrlNormalizer {
    const val DEFAULT_SEARCH_TEMPLATE = "https://www.google.com/search?q=%s"

    private val SCHEME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")
    private val IPV4_REGEX = Regex("^(\\d{1,3}\\.){3}\\d{1,3}(:\\d{1,5})?(/.*)?$")
    private val DOMAIN_REGEX = Regex("^[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}(:\\d{1,5})?(/.*)?$")
    private val LOCALHOST_REGEX = Regex("^localhost(:\\d{1,5})?(/.*)?$", RegexOption.IGNORE_CASE)

    fun normalize(
        rawInput: String,
        searchTemplate: String = DEFAULT_SEARCH_TEMPLATE
    ): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return "about:blank"

        if (trimmed.equals("about:blank", ignoreCase = true)) {
            return "about:blank"
        }

        if (SCHEME_REGEX.matches(trimmed)) {
            return trimmed
        }

        // No whitespace -> check if it looks like a host/IP/domain
        if (!trimmed.any { it.isWhitespace() }) {
            if (LOCALHOST_REGEX.matches(trimmed) || isPrivateIpv4(trimmed)) {
                return "http://$trimmed"
            }
            if (IPV4_REGEX.matches(trimmed) || DOMAIN_REGEX.matches(trimmed)) {
                return "https://$trimmed"
            }
        }

        val encoded = URLEncoder.encode(trimmed, StandardCharsets.UTF_8.name())
        return searchTemplate.replace("%s", encoded)
    }

    private fun isPrivateIpv4(input: String): Boolean {
        if (!IPV4_REGEX.matches(input)) return false
        val host = input.substringBefore('/').substringBefore(':')
        return host.startsWith("192.168.") ||
            host.startsWith("10.") ||
            host.startsWith("127.") ||
            is172Private(host)
    }

    private fun is172Private(host: String): Boolean {
        if (!host.startsWith("172.")) return false
        val secondOctet = host.removePrefix("172.").substringBefore('.').toIntOrNull() ?: return false
        return secondOctet in 16..31
    }
}

/**
 * Lightweight ad-domain and external-scheme guard for Android TV video streaming sites.
 */
object AdBlockGuard {
    private val ALLOWED_SCHEMES = setOf("http", "https", "about")

    private val BLOCKED_AD_HOSTS = setOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adnxs.com",
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "exoclick.com",
        "juicyads.com",
        "trafficjunky.net",
        "taboola.com",
        "outbrain.com",
        "adsterra.com",
        "hilltopads.net",
        "clickadu.com",
        "mgid.com",
        // WebRTC P2P HLS engines that buffer video segments in JS RAM on low-memory TVs
        "swarmcloud.net",
        "cdnbye.com",
        "p2pengine.net"
    )

    fun isAllowedScheme(url: String): Boolean {
        if (url.equals("about:blank", ignoreCase = true)) return true
        val scheme = url.substringBefore("://", "").lowercase(Locale.US)
        if (scheme.isEmpty()) {
            // Non-hierarchical schemes like mailto:, tel:, intent:, javascript:
            val colonScheme = url.substringBefore(':', "").lowercase(Locale.US)
            return colonScheme in ALLOWED_SCHEMES
        }
        return scheme in ALLOWED_SCHEMES
    }

    fun isAdHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val end = if (host.endsWith('.')) host.length - 1 else host.length
        if (end <= 0) return false
        val normalized = (if (end == host.length) host else host.substring(0, end)).lowercase(Locale.US)
        for (blocked in BLOCKED_AD_HOSTS) {
            if (normalized == blocked) return true
            val prefixLen = normalized.length - blocked.length
            if (prefixLen >= 2 && normalized[prefixLen - 1] == '.' && normalized.endsWith(blocked)) {
                return true
            }
        }
        return false
    }

    fun shouldBlockNavigation(
        url: String,
        isForMainFrame: Boolean,
        hasGesture: Boolean,
        currentPageHost: String?
    ): Boolean {
        if (!isAllowedScheme(url)) return true
        if (url.equals("about:blank", ignoreCase = true)) return false

        val targetHost = extractHost(url)
        if (isAdHost(targetHost)) return true

        // Guard against unsolicited cross-domain popup redirects on main frame without user gesture
        if (isForMainFrame && !hasGesture && !currentPageHost.isNullOrBlank() && !targetHost.isNullOrBlank()) {
            if (!isSameRootDomain(currentPageHost, targetHost) && looksLikeAdRedirectPath(url)) {
                return true
            }
        }
        return false
    }

    internal fun extractHost(url: String): String? {
        return try {
            val withoutScheme = url.substringAfter("://", "")
            if (withoutScheme.isEmpty()) return null
            withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
                .substringBefore(':').lowercase(Locale.US)
        } catch (_: Exception) {
            null
        }
    }

    internal fun isSameRootDomain(hostA: String, hostB: String): Boolean {
        val a = hostA.lowercase(Locale.US).removePrefix("www.")
        val b = hostB.lowercase(Locale.US).removePrefix("www.")
        return a == b || a.endsWith(".$b") || b.endsWith(".$a")
    }

    private fun looksLikeAdRedirectPath(url: String): Boolean {
        val lower = url.lowercase(Locale.US)
        return lower.contains("/pop") ||
            lower.contains("clickid=") ||
            lower.contains("ad_redirect") ||
            lower.contains("popup")
    }
}

/**
 * Pure helper for detecting playable HLS (.m3u8) and MP4 (.mp4) stream URLs
 * while filtering out media segments (.ts/.m4s), images, scripts, and blob URLs.
 */
object StreamSniffer {
    private val IGNORED_EXTENSIONS = setOf(
        ".ts", ".m4s", ".key", ".jpg", ".jpeg", ".png", ".webp",
        ".gif", ".js", ".css", ".woff", ".woff2", ".svg", ".json", ".vtt", ".srt"
    )

    fun isPlayableStreamUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        val lower = trimmed.lowercase(Locale.US)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return false
        }
        val pathOnly = lower.substringBefore('?').substringBefore('#')
        if (IGNORED_EXTENSIONS.any { pathOnly.endsWith(it) }) {
            return false
        }
        if (pathOnly.endsWith(".m3u8") || pathOnly.endsWith(".mp4")) {
            return true
        }
        val query = lower.substringAfter('?', "").substringBefore('#')
        if (query.isNotEmpty() &&
            (query.contains(".m3u8") || query.contains("=m3u8") ||
                query.contains(".mp4") || query.contains("=mp4"))
        ) {
            return true
        }
        return false
    }
}

data class CapturedStream(
    val url: String,
    val headers: Map<String, String>
)

/**
 * WebViewClient enforcing popup/external-scheme blocking, basic ad-redirect guarding,
 * stream URL capture for native ExoPlayer handoff, and reporting page navigation state.
 */
class BrowserWebViewClient(
    private val onPageStartedCallback: ((url: String) -> Unit)? = null,
    private val onPageFinishedCallback: ((url: String, canGoBack: Boolean, canGoForward: Boolean) -> Unit)? = null,
    private val onRenderProcessGoneCallback: ((didCrash: Boolean) -> Unit)? = null
) : WebViewClient() {

    @Volatile
    private var currentHost: String? = null

    @Volatile
    var latestStream: CapturedStream? = null
        private set

    fun clearCapturedStream() {
        latestStream = null
    }

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        val uri: Uri = request?.url ?: return false
        val url = uri.toString()

        if (AdBlockGuard.shouldBlockNavigation(
                url = url,
                isForMainFrame = request.isForMainFrame,
                hasGesture = request.hasGesture(),
                currentPageHost = currentHost
            )
        ) {
            return true
        }
        return false
    }

    override fun shouldInterceptRequest(
        view: WebView?,
        request: WebResourceRequest?
    ): WebResourceResponse? {
        val uri = request?.url
        val host = uri?.host
        if (AdBlockGuard.isAdHost(host)) {
            return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        }
        val url = uri?.toString()
        if (StreamSniffer.isPlayableStreamUrl(url) && url != null) {
            val capturedHeaders = buildStreamHeaders(url, request.requestHeaders)
            latestStream = CapturedStream(url = url, headers = capturedHeaders)
        }
        return super.shouldInterceptRequest(view, request)
    }

    private fun buildStreamHeaders(
        url: String,
        requestHeaders: Map<String, String>?
    ): Map<String, String> {
        val headers = LinkedHashMap<String, String>(4)
        requestHeaders?.forEach { (key, value) ->
            when {
                key.equals("User-Agent", ignoreCase = true) -> headers["User-Agent"] = value
                key.equals("Referer", ignoreCase = true) -> headers["Referer"] = value
                key.equals("Origin", ignoreCase = true) -> headers["Origin"] = value
            }
        }
        val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
        if (!cookie.isNullOrBlank()) {
            headers["Cookie"] = cookie
        }
        return headers
    }

    override fun onReceivedSslError(
        view: WebView?,
        handler: SslErrorHandler?,
        error: SslError?
    ) {
        // Older Android TV devices (e.g. Android 11) often lack newer root/intermediate CAs
        // used by video CDNs, causing ERR_CERT_AUTHORITY_INVALID (-202) and endless buffering.
        Log.w(TAG, "Proceeding past SSL error ${error?.primaryError} for ${error?.url}")
        handler?.proceed()
    }

    override fun onReceivedError(
        view: WebView?,
        request: WebResourceRequest?,
        error: WebResourceError?
    ) {
        super.onReceivedError(view, request, error)
        Log.w(TAG, "WebView error ${error?.errorCode} (${error?.description}) on ${request?.url}")
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        view?.evaluateJavascript(DISABLE_WEBRTC_P2P_JS, null)
        if (!url.isNullOrBlank()) {
            if (url == view?.url) {
                latestStream = null
            }
            currentHost = AdBlockGuard.extractHost(url)
            onPageStartedCallback?.invoke(url)
        }
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        view?.evaluateJavascript(DISABLE_WEBRTC_P2P_JS, null)
        view?.evaluateJavascript(VideoRemoteControl.buildAutoFullscreenScript(), null)
        val resolvedUrl = url ?: view?.url.orEmpty()
        onPageFinishedCallback?.invoke(
            resolvedUrl,
            view?.canGoBack() == true,
            view?.canGoForward() == true
        )
    }

    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
        val didCrash = detail?.didCrash() == true
        Log.e(TAG, "WebView render process gone (didCrash=$didCrash)")
        onRenderProcessGoneCallback?.invoke(didCrash)
        return true
    }

    companion object {
        private const val TAG = "BrowserWebViewClient"
        private const val DISABLE_WEBRTC_P2P_JS =
            "(function(){try{window.RTCPeerConnection=undefined;window.webkitRTCPeerConnection=undefined;" +
                "if(window.Hls&&window.Hls.DefaultConfig){var c=window.Hls.DefaultConfig;" +
                "c.maxBufferLength=15;c.maxMaxBufferLength=30;c.backBufferLength=10;}" +
                "}catch(e){}})();"
    }
}
