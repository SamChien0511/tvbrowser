package com.tvbrowser.remote

import java.io.BufferedInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.BindException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight embedded HTTP server using [ServerSocket] with zero external dependencies.
 * Serves a mobile-friendly web UI for typing URLs/search queries, quick-launching
 * pinned sites, and sending basic remote actions to the TV browser.
 */
class LocalHttpServer(
    private val requestedPort: Int = DEFAULT_PORT,
    private val listener: RemoteCommandListener? = null
) {

    enum class RemoteAction {
        BACK,
        FORWARD,
        REFRESH,
        PLAY_PAUSE
    }

    interface RemoteCommandListener {
        fun onNavigate(input: String)
        fun onTypeText(text: String) {}
        fun onAction(action: RemoteAction)
    }

    private val running = AtomicBoolean(false)
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var acceptThread: Thread? = null
    @Volatile
    private var executor: ExecutorService? = null

    @Volatile
    var actualPort: Int = -1
        private set

    fun isRunning(): Boolean = running.get()

    /**
     * Starts the HTTP server on [requestedPort] (falling back to an ephemeral port if busy).
     * Returns the actual bound port.
     */
    @Synchronized
    fun start(): Int {
        if (running.get() && actualPort > 0) {
            return actualPort
        }

        val socket = try {
            ServerSocket(requestedPort)
        } catch (_: BindException) {
            ServerSocket(0)
        }

        serverSocket = socket
        actualPort = socket.localPort
        running.set(true)
        executor = Executors.newFixedThreadPool(MAX_WORKER_THREADS)

        val thread = Thread({
            while (running.get()) {
                try {
                    val client = socket.accept()
                    executor?.execute { handleClient(client) }
                } catch (_: IOException) {
                    if (!running.get()) break
                }
            }
        }, "TVBrowser-HttpAccept").apply {
            isDaemon = true
            start()
        }
        acceptThread = thread
        return actualPort
    }

    /**
     * Stops the HTTP server and releases the [ServerSocket] and worker threads.
     */
    @Synchronized
    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: IOException) {
        }
        serverSocket = null
        executor?.shutdownNow()
        executor = null
        acceptThread = null
        actualPort = -1
    }

    fun getServerUrl(ipAddress: String? = getLocalIpv4Address()): String {
        val host = ipAddress?.takeIf { it.isNotBlank() } ?: "127.0.0.1"
        val port = if (actualPort > 0) actualPort else requestedPort
        return "http://$host:$port"
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            try {
                socket.soTimeout = SOCKET_TIMEOUT_MS
                val input = BufferedInputStream(socket.getInputStream())
                val request = readHttpRequest(input) ?: return
                val out = socket.getOutputStream()

                when {
                    request.method == "OPTIONS" -> {
                        writeResponse(out, 204, "text/plain; charset=utf-8", "")
                    }
                    request.method == "GET" && request.path == "/" -> {
                        writeResponse(out, 200, "text/html; charset=utf-8", buildMobileHtmlPage())
                    }
                    request.method == "GET" && request.path == "/health" -> {
                        writeResponse(out, 200, "application/json; charset=utf-8", """{"status":"ok"}""")
                    }
                    request.method == "POST" && request.path == "/navigate" -> {
                        handleNavigate(out, request.body, request.contentType)
                    }
                    request.method == "POST" && request.path == "/type" -> {
                        handleType(out, request.body, request.contentType)
                    }
                    request.method == "POST" && request.path == "/action" -> {
                        handleAction(out, request.body, request.contentType)
                    }
                    else -> {
                        writeResponse(
                            out,
                            404,
                            "application/json; charset=utf-8",
                            """{"ok":false,"error":"Not found"}"""
                        )
                    }
                }
            } catch (_: IOException) {
            }
        }
    }

    private fun handleNavigate(out: OutputStream, body: String, contentType: String) {
        val value = extractParam(body, contentType, "url")
            ?: extractParam(body, contentType, "query")
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            writeResponse(
                out,
                400,
                "application/json; charset=utf-8",
                """{"ok":false,"error":"Missing url or query"}"""
            )
            return
        }

        listener?.onNavigate(trimmed)
        writeResponse(
            out,
            200,
            "application/json; charset=utf-8",
            """{"ok":true,"input":"${escapeJson(trimmed)}"}"""
        )
    }

    private fun handleType(out: OutputStream, body: String, contentType: String) {
        val value = extractParam(body, contentType, "text")
            ?: extractParam(body, contentType, "input")
            ?: extractParam(body, contentType, "value")
        val text = value.orEmpty()
        if (text.isEmpty()) {
            writeResponse(
                out,
                400,
                "application/json; charset=utf-8",
                """{"ok":false,"error":"Missing text parameter"}"""
            )
            return
        }
        listener?.onTypeText(text)
        writeResponse(
            out,
            200,
            "application/json; charset=utf-8",
            """{"ok":true,"text":"${escapeJson(text)}"}"""
        )
    }

    private fun handleAction(out: OutputStream, body: String, contentType: String) {
        val rawAction = extractParam(body, contentType, "action")?.trim()?.lowercase()
        val action = when (rawAction) {
            "back" -> RemoteAction.BACK
            "forward" -> RemoteAction.FORWARD
            "refresh", "reload" -> RemoteAction.REFRESH
            "play_pause", "play-pause", "playpause" -> RemoteAction.PLAY_PAUSE
            else -> null
        }
        if (action == null) {
            writeResponse(
                out,
                400,
                "application/json; charset=utf-8",
                """{"ok":false,"error":"Unknown action"}"""
            )
            return
        }

        listener?.onAction(action)
        writeResponse(
            out,
            200,
            "application/json; charset=utf-8",
            """{"ok":true,"action":"${action.name.lowercase()}"}"""
        )
    }

    private data class HttpRequest(
        val method: String,
        val path: String,
        val contentType: String,
        val body: String
    )

    private fun readHttpRequest(input: BufferedInputStream): HttpRequest? {
        val headerBytes = readUntilHeaderEnd(input) ?: return null
        val headerText = String(headerBytes, StandardCharsets.UTF_8)
        val lines = headerText.split("\r\n")
        if (lines.isEmpty()) return null

        val requestLineParts = lines[0].split(' ')
        if (requestLineParts.size < 2) return null
        val method = requestLineParts[0].uppercase()
        val rawTarget = requestLineParts[1]
        val path = rawTarget.substringBefore('?')

        var contentLength = 0
        var contentType = ""
        for (i in 1 until lines.size) {
            val line = lines[i]
            val colonIdx = line.indexOf(':')
            if (colonIdx <= 0) continue
            val name = line.substring(0, colonIdx).trim().lowercase()
            val value = line.substring(colonIdx + 1).trim()
            when (name) {
                "content-length" -> contentLength = value.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
                "content-type" -> contentType = value.lowercase()
            }
        }

        val body = if (contentLength > 0) {
            val buffer = ByteArray(contentLength)
            var totalRead = 0
            while (totalRead < contentLength) {
                val read = input.read(buffer, totalRead, contentLength - totalRead)
                if (read < 0) break
                totalRead += read
            }
            String(buffer, 0, totalRead, StandardCharsets.UTF_8)
        } else {
            ""
        }

        return HttpRequest(method, path, contentType, body)
    }

    private fun readUntilHeaderEnd(input: BufferedInputStream): ByteArray? {
        val buffer = ByteArray(MAX_HEADER_BYTES)
        var size = 0
        while (size < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) return null
            buffer[size++] = b.toByte()
            if (size >= 4 &&
                buffer[size - 4] == '\r'.code.toByte() &&
                buffer[size - 3] == '\n'.code.toByte() &&
                buffer[size - 2] == '\r'.code.toByte() &&
                buffer[size - 1] == '\n'.code.toByte()
            ) {
                return buffer.copyOf(size - 4)
            }
        }
        return null
    }

    private fun writeResponse(
        out: OutputStream,
        statusCode: Int,
        contentType: String,
        body: String
    ) {
        val statusText = when (statusCode) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            404 -> "Not Found"
            else -> "OK"
        }
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(statusText).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(StandardCharsets.UTF_8))
        if (bodyBytes.isNotEmpty()) {
            out.write(bodyBytes)
        }
        out.flush()
    }

    companion object {
        const val DEFAULT_PORT = 8765
        private const val MAX_WORKER_THREADS = 4
        private const val SOCKET_TIMEOUT_MS = 5000
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 64 * 1024

        internal fun extractParam(body: String, contentType: String, key: String): String? {
            if (body.isBlank()) return null
            if (contentType.contains("application/json") || body.trimStart().startsWith("{")) {
                val pattern = Regex(""""$key"\s*:\s*"((?:\\.|[^"\\])*)"""")
                val match = pattern.find(body) ?: return null
                return unescapeJson(match.groupValues[1])
            }
            return body.split('&')
                .mapNotNull { pair ->
                    val eqIdx = pair.indexOf('=')
                    if (eqIdx <= 0) return@mapNotNull null
                    val k = URLDecoder.decode(pair.substring(0, eqIdx), "UTF-8")
                    if (k != key) return@mapNotNull null
                    URLDecoder.decode(pair.substring(eqIdx + 1), "UTF-8")
                }
                .firstOrNull()
        }

        private fun unescapeJson(value: String): String {
            return value
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\/", "/")
                .replace("\\n", "\n")
                .replace("\\r", "\r")
                .replace("\\t", "\t")
        }

        private fun escapeJson(value: String): String {
            return value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "")
        }

        fun getLocalIpv4Address(): String? {
            return try {
                val candidates = mutableListOf<String>()
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
                for (iface in interfaces) {
                    if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                    val addresses = iface.inetAddresses
                    for (addr in addresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val host = addr.hostAddress ?: continue
                            if (addr.isSiteLocalAddress) {
                                return host
                            }
                            candidates.add(host)
                        }
                    }
                }
                candidates.firstOrNull()
            } catch (_: Exception) {
                null
            }
        }

        internal fun buildMobileHtmlPage(): String = """
<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0" />
  <title>TVBrowser Remote</title>
  <style>
    * { box-sizing: border-box; }
    body {
      margin: 0; padding: 20px; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
      background: #121418; color: #f8fafc;
    }
    .card {
      max-width: 480px; margin: 0 auto; background: #1e222a; border: 1px solid rgba(255,255,255,0.12);
      border-radius: 16px; padding: 20px;
    }
    h1 { margin: 0 0 6px; font-size: 20px; }
    p { margin: 0 0 16px; color: #94a3b8; font-size: 14px; }
    input[type="text"] {
      width: 100%; padding: 14px; border-radius: 10px; border: 1px solid #334155;
      background: #0f172a; color: #f8fafc; font-size: 16px; margin-bottom: 10px;
    }
    button {
      border: 0; border-radius: 10px; padding: 12px 14px; font-size: 15px; font-weight: 600;
      cursor: pointer; color: #fff; background: #3b82f6;
    }
    button:active { opacity: 0.85; }
    .full { width: 100%; }
    .section-title { margin: 18px 0 10px; font-size: 13px; color: #94a3b8; text-transform: uppercase; letter-spacing: 0.05em; }
    .grid-2 { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }
    .secondary { background: #334155; }
    .accent-green { background: #10b981; }
    .status { margin-top: 14px; min-height: 20px; font-size: 13px; color: #60a5fa; text-align: center; }
  </style>
</head>
<body>
  <div class="card">
    <h1>TVBrowser Remote</h1>
    <p>Send a URL, search query, or type text into the focused TV input box.</p>
    <form onsubmit="sendUrl(event)">
      <input id="urlInput" type="text" placeholder="URL, search keywords, or text to type" autocomplete="off" autocapitalize="none" />
      <div class="grid-2">
        <button type="submit">Go / Search</button>
        <button class="accent-green" type="button" onclick="sendText()">Type in TV Box</button>
      </div>
    </form>

    <div class="section-title">Quick Launch</div>
    <div class="grid-2">
      <button class="secondary" type="button" onclick="quickOpen('https://www.google.com')">Google</button>
      <button class="secondary" type="button" onclick="quickOpen('https://www.wikipedia.org')">Wikipedia</button>
    </div>

    <div class="section-title">Remote Controls</div>
    <div class="grid-2">
      <button class="secondary" type="button" onclick="sendAction('back')">Back</button>
      <button class="secondary" type="button" onclick="sendAction('forward')">Forward</button>
      <button class="secondary" type="button" onclick="sendAction('refresh')">Refresh</button>
      <button class="secondary" type="button" onclick="sendAction('play_pause')">Play / Pause</button>
    </div>

    <div id="status" class="status"></div>
  </div>

  <script>
    const statusEl = document.getElementById('status');
    async function sendUrl(e) {
      e.preventDefault();
      const input = document.getElementById('urlInput');
      const val = input.value.trim();
      if (!val) return;
      await postJson('/navigate', { url: val }, 'Sent: ' + val);
      input.value = '';
    }
    async function sendText() {
      const input = document.getElementById('urlInput');
      const val = input.value;
      if (!val) return;
      await postJson('/type', { text: val }, 'Typed into TV input: ' + val);
      input.value = '';
    }
    async function quickOpen(url) {
      await postJson('/navigate', { url: url }, 'Opening ' + url);
    }
    async function sendAction(action) {
      await postJson('/action', { action: action }, 'Action: ' + action);
    }
    async function postJson(path, payload, okMsg) {
      try {
        const res = await fetch(path, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(payload)
        });
        if (res.ok) {
          statusEl.textContent = okMsg;
        } else {
          statusEl.textContent = 'Request failed (' + res.status + ')';
        }
      } catch (err) {
        statusEl.textContent = 'Connection error';
      }
    }
  </script>
</body>
</html>
""".trimIndent()
    }
}
