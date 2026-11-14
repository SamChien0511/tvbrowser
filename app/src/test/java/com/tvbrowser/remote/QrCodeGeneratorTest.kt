package com.tvbrowser.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeGeneratorTest {

    @Test
    fun encodeMatrixGeneratesExpectedDimensionsAndModules() {
        val matrix = QrCodeGenerator.encodeMatrix("http://192.168.1.100:8765", sizePx = 256)
        assertEquals(256, matrix.width)
        assertEquals(256, matrix.height)

        var darkCount = 0
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix[x, y]) darkCount++
            }
        }
        assertTrue(darkCount > 0)
        assertTrue(darkCount < matrix.width * matrix.height)
    }

    @Test(expected = IllegalArgumentException::class)
    fun encodeMatrixRejectsBlankContent() {
        QrCodeGenerator.encodeMatrix("   ")
    }

    @Test(expected = IllegalArgumentException::class)
    fun encodeMatrixRejectsNonPositiveSize() {
        QrCodeGenerator.encodeMatrix("http://127.0.0.1:8765", sizePx = 0)
    }
}
