package com.tvbrowser.remote

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

class LocalHttpServerTest {

    private var server: LocalHttpServer? = null

    @After
    fun tearDown() {
        server?.stop()
        server = null
    }

    @Test
    fun servesMobileHtmlAndHandlesNavigateAndActionRequests() {
        val navigated = CopyOnWriteArrayList<String>()
        val typed = CopyOnWriteArrayList<String>()
        val actions = CopyOnWriteArrayList<LocalHttpServer.RemoteAction>()

        val instance = LocalHttpServer(
            requestedPort = 0,
            listener = object : LocalHttpServer.RemoteCommandListener {
                override fun onNavigate(input: String) {
                    navigated.add(input)
                }

                override fun onTypeText(text: String) {
                    typed.add(text)
                }

                override fun onAction(action: LocalHttpServer.RemoteAction) {
                    actions.add(action)
                }
            }
        )
        server = instance
        val port = instance.start()
        assertTrue(port > 0)
        assertTrue(instance.isRunning())

        val baseUrl = "http://127.0.0.1:$port"

        val homeRes = httpGet("$baseUrl/")
        assertEquals(200, homeRes.first)
        assertTrue(homeRes.second.contains("TVBrowser Remote"))
        assertTrue(homeRes.second.contains("https://www.google.com"))
        assertTrue(homeRes.second.contains("https://www.wikipedia.org"))
        assertTrue(homeRes.second.contains("/type"))
        assertTrue(homeRes.second.contains("Type in TV Box"))

        val healthRes = httpGet("$baseUrl/health")
        assertEquals(200, healthRes.first)
        assertTrue(healthRes.second.contains("ok"))

        val navJsonRes = httpPost(
            "$baseUrl/navigate",
            "application/json",
            """{"url":"https://www.wikipedia.org"}"""
        )
        assertEquals(200, navJsonRes.first)

        val navFormRes = httpPost(
            "$baseUrl/navigate",
            "application/x-www-form-urlencoded",
            "url=hello+world"
        )
        assertEquals(200, navFormRes.first)

        assertEquals(listOf("https://www.wikipedia.org", "hello world"), navigated)

        assertEquals(200, httpPost("$baseUrl/type", "application/json", """{"text":"my secret 123"}""").first)
        assertEquals(400, httpPost("$baseUrl/type", "application/json", """{"text":""}""").first)
        assertEquals(listOf("my secret 123"), typed)

        assertEquals(200, httpPost("$baseUrl/action", "application/json", """{"action":"back"}""").first)
        assertEquals(200, httpPost("$baseUrl/action", "application/json", """{"action":"forward"}""").first)
        assertEquals(200, httpPost("$baseUrl/action", "application/json", """{"action":"refresh"}""").first)
        assertEquals(200, httpPost("$baseUrl/action", "application/json", """{"action":"play_pause"}""").first)

        assertEquals(
            listOf(
                LocalHttpServer.RemoteAction.BACK,
                LocalHttpServer.RemoteAction.FORWARD,
                LocalHttpServer.RemoteAction.REFRESH,
                LocalHttpServer.RemoteAction.PLAY_PAUSE
            ),
            actions
        )

        assertEquals(400, httpPost("$baseUrl/navigate", "application/json", """{"url":"   "}""").first)
        assertEquals(400, httpPost("$baseUrl/action", "application/json", """{"action":"invalid"}""").first)
        assertEquals(404, httpGet("$baseUrl/unknown").first)

        instance.stop()
        assertFalse(instance.isRunning())
    }

    private fun httpGet(url: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 3000
            readTimeout = 3000
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to body
    }

    private fun httpPost(url: String, contentType: String, body: String): Pair<Int, String> {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 3000
            readTimeout = 3000
            setRequestProperty("Content-Type", contentType)
            setFixedLengthStreamingMode(bytes.size)
        }
        conn.outputStream.use { it.write(bytes) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val responseBody = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to responseBody
    }
}
