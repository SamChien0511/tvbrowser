package com.tvbrowser.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockGuardTest {

    @Test
    fun `allows http https and about blank`() {
        assertTrue(AdBlockGuard.isAllowedScheme("https://www.kubb.tv"))
        assertTrue(AdBlockGuard.isAllowedScheme("http://192.168.1.1:8080"))
        assertTrue(AdBlockGuard.isAllowedScheme("about:blank"))
    }

    @Test
    fun `blocks external app schemes`() {
        assertFalse(AdBlockGuard.isAllowedScheme("intent://scan/#Intent;end"))
        assertFalse(AdBlockGuard.isAllowedScheme("market://details?id=com.example"))
        assertFalse(AdBlockGuard.isAllowedScheme("tel:123456"))
        assertFalse(AdBlockGuard.isAllowedScheme("weixin://dl/business"))
    }

    @Test
    fun `detects known ad hosts and subdomains`() {
        assertTrue(AdBlockGuard.isAdHost("doubleclick.net"))
        assertTrue(AdBlockGuard.isAdHost("doubleclick.net."))
        assertTrue(AdBlockGuard.isAdHost("ADS.POPADS.NET"))
        assertTrue(AdBlockGuard.isAdHost("swarmcloud.net"))
        assertTrue(AdBlockGuard.isAdHost("tracker.swarmcloud.net"))
        assertTrue(AdBlockGuard.isAdHost("cdnbye.com"))
        assertTrue(AdBlockGuard.isAdHost("p2pengine.net"))
        assertFalse(AdBlockGuard.isAdHost("notdoubleclick.net"))
        assertFalse(AdBlockGuard.isAdHost(""))
        assertFalse(AdBlockGuard.isAdHost(null))
        assertFalse(AdBlockGuard.isAdHost("www.kubb.tv"))
        assertFalse(AdBlockGuard.isAdHost("ub1818.com"))
    }

    @Test
    fun `blocks unsolicited cross-domain popup redirect without gesture`() {
        assertTrue(
            AdBlockGuard.shouldBlockNavigation(
                url = "https://other-site.com/popup?clickid=123",
                isForMainFrame = true,
                hasGesture = false,
                currentPageHost = "www.kubb.tv"
            )
        )
        assertFalse(
            AdBlockGuard.shouldBlockNavigation(
                url = "https://cdn.kubb.tv/stream/video.m3u8",
                isForMainFrame = true,
                hasGesture = false,
                currentPageHost = "www.kubb.tv"
            )
        )
    }
}
