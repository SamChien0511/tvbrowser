package com.tvbrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FullscreenPlayerOverlayTest {

    @Test
    fun formatTimeFormatsMinutesAndSeconds() {
        assertEquals("00:00", FullscreenPlayerOverlayView.formatTime(0.0))
        assertEquals("00:09", FullscreenPlayerOverlayView.formatTime(9.7))
        assertEquals("01:05", FullscreenPlayerOverlayView.formatTime(65.0))
        assertEquals("59:59", FullscreenPlayerOverlayView.formatTime(3599.0))
    }

    @Test
    fun formatTimeFormatsHoursWhenOverOneHour() {
        assertEquals("01:00:00", FullscreenPlayerOverlayView.formatTime(3600.0))
        assertEquals("02:15:42", FullscreenPlayerOverlayView.formatTime(8142.9))
    }

    @Test
    fun formatTimeHandlesNegativeAndNonFiniteValues() {
        assertEquals("00:00", FullscreenPlayerOverlayView.formatTime(-15.0))
        assertEquals("00:00", FullscreenPlayerOverlayView.formatTime(Double.NaN))
        assertEquals("00:00", FullscreenPlayerOverlayView.formatTime(Double.POSITIVE_INFINITY))
        assertEquals("00:00", FullscreenPlayerOverlayView.formatTime(Double.NEGATIVE_INFINITY))
    }
}
