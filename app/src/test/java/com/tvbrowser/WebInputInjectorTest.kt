package com.tvbrowser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebInputInjectorTest {

    @Test
    fun `escapes special characters and includes React-compatible value setter`() {
        val script = WebInputInjector.buildFocusInputScript("hello 'world' \"test\"\n<ok>\\end")
        assertTrue(script.contains("hello \\'world\\' \\\"test\\\"\\n\\u003Cok\\u003E\\\\end"))
        assertFalse(script.contains("<ok>"))
        assertTrue(script.contains("HTMLInputElement"))
        assertTrue(script.contains("HTMLTextAreaElement"))
        assertTrue(script.contains("isContentEditable"))
        assertTrue(script.contains("dispatchEvent"))
    }
}
