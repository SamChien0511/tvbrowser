package com.tvbrowser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LastUrlHelperTest {

    @Test
    fun `accepts valid http and https urls`() {
        assertTrue(LastUrlHelper.isRestorableUrl("https://www.google.com"))
        assertTrue(LastUrlHelper.isRestorableUrl("http://192.168.1.10:8080/watch?v=1"))
        assertTrue(LastUrlHelper.isRestorableUrl("  HTTPS://example.org/path  "))
    }

    @Test
    fun `rejects blank non-http schemes and bare schemes`() {
        assertFalse(LastUrlHelper.isRestorableUrl(null))
        assertFalse(LastUrlHelper.isRestorableUrl(""))
        assertFalse(LastUrlHelper.isRestorableUrl("   "))
        assertFalse(LastUrlHelper.isRestorableUrl("about:blank"))
        assertFalse(LastUrlHelper.isRestorableUrl("javascript:alert(1)"))
        assertFalse(LastUrlHelper.isRestorableUrl("data:text/html,<h1>hi</h1>"))
        assertFalse(LastUrlHelper.isRestorableUrl("file:///android_asset/index.html"))
        assertFalse(LastUrlHelper.isRestorableUrl("https://"))
        assertFalse(LastUrlHelper.isRestorableUrl("http://"))
    }
}
