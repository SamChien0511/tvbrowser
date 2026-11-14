package com.tvbrowser.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class UrlNormalizerTest {

    @Test
    fun `empty and blank input returns about blank`() {
        assertEquals("about:blank", UrlNormalizer.normalize(""))
        assertEquals("about:blank", UrlNormalizer.normalize("   "))
    }

    @Test
    fun `preserves explicit http and https schemes`() {
        assertEquals("https://ub1818.com", UrlNormalizer.normalize("https://ub1818.com"))
        assertEquals("http://www.kubb.tv/play/123", UrlNormalizer.normalize("  http://www.kubb.tv/play/123  "))
    }

    @Test
    fun `prepends https for bare domains`() {
        assertEquals("https://ub1818.com", UrlNormalizer.normalize("ub1818.com"))
        assertEquals("https://www.kubb.tv/list", UrlNormalizer.normalize("www.kubb.tv/list"))
    }

    @Test
    fun `prepends http for localhost and private LAN IPs`() {
        assertEquals("http://localhost:8080", UrlNormalizer.normalize("localhost:8080"))
        assertEquals("http://192.168.1.50:8888", UrlNormalizer.normalize("192.168.1.50:8888"))
        assertEquals("http://10.0.0.5", UrlNormalizer.normalize("10.0.0.5"))
    }

    @Test
    fun `converts multi-word or non-domain text into search query`() {
        assertEquals(
            "https://www.google.com/search?q=android+tv+movies",
            UrlNormalizer.normalize("android tv movies")
        )
        assertEquals(
            "https://www.google.com/search?q=kubb",
            UrlNormalizer.normalize("kubb")
        )
    }
}
