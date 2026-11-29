package com.tvbrowser.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordAutofillScriptTest {

    @Test
    fun `escapes quotes newlines and script-breaking characters`() {
        val escaped = PasswordAutofillScript.escapeJsString("a'b\"c\\d\ne<script>")
        assertEquals("a\\'b\\\"c\\\\d\\ne\\u003Cscript\\u003E", escaped)
    }

    @Test
    fun `capture script hooks submit enter and click via bridge`() {
        val js = PasswordAutofillScript.buildCaptureScript()
        assertTrue(js.contains(PasswordAutofillScript.BRIDGE_NAME))
        assertTrue(js.contains("onFormSubmitted"))
        assertTrue(js.contains("addEventListener('submit'"))
        assertTrue(js.contains("addEventListener('keydown'"))
        assertTrue(js.contains("addEventListener('click'"))
    }

    @Test
    fun `autofill script uses native setter dispatches events and disconnects observer`() {
        val js = PasswordAutofillScript.buildAutofillScript("alice'1", "p@ss\\2")
        assertTrue(js.contains("HTMLInputElement.prototype"))
        assertTrue(js.contains("new Event('input'"))
        assertTrue(js.contains("new Event('change'"))
        assertTrue(js.contains("MutationObserver"))
        assertTrue(js.contains("obs.disconnect()"))
        assertTrue(js.contains("onAutofillDone"))
        assertTrue(js.contains("alice\\'1"))
        assertTrue(js.contains("p@ss\\\\2"))
    }

    @Test
    fun `bridge ignores blank host or empty password`() {
        var called = 0
        val bridge = PasswordBridge(
            onCredentialsSubmitted = { _, _, _ -> called++ },
            onAutofillApplied = {}
        )
        bridge.onFormSubmitted("", "user", "pass")
        bridge.onFormSubmitted("example.com", "user", "")
        assertEquals(0, called)

        bridge.onFormSubmitted("example.com", "user", "pass")
        assertEquals(1, called)
    }
}
