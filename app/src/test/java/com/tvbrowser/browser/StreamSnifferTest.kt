package com.tvbrowser.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamSnifferTest {

    @Test
    fun `matches m3u8 and mp4 http and https urls`() {
        assertTrue(StreamSniffer.isPlayableStreamUrl("https://cdn.example.com/hls/index.m3u8"))
        assertTrue(StreamSniffer.isPlayableStreamUrl("https://cdn.example.com/hls/index.m3u8?token=abc&t=123"))
        assertTrue(StreamSniffer.isPlayableStreamUrl("http://media.example.com/video/movie.MP4#t=10"))
        assertTrue(StreamSniffer.isPlayableStreamUrl("https://cdn.example.com/play?url=https://a.com/v.m3u8"))
        assertTrue(StreamSniffer.isPlayableStreamUrl("https://cdn.example.com/stream?format=m3u8&id=99"))
    }

    @Test
    fun `rejects segments images scripts and non-http schemes`() {
        assertFalse(StreamSniffer.isPlayableStreamUrl("https://cdn.example.com/hls/seg001.ts"))
        assertFalse(StreamSniffer.isPlayableStreamUrl("https://cdn.example.com/hls/seg001.m4s?v=1"))
        assertFalse(StreamSniffer.isPlayableStreamUrl("https://cdn.example.com/hls/enc.key"))
        assertFalse(StreamSniffer.isPlayableStreamUrl("https://cdn.example.com/poster.jpg"))
        assertFalse(StreamSniffer.isPlayableStreamUrl("https://cdn.example.com/app.js?file=test.m3u8"))
        assertFalse(StreamSniffer.isPlayableStreamUrl("blob:https://ub1818.com/1234-5678"))
        assertFalse(StreamSniffer.isPlayableStreamUrl(null))
        assertFalse(StreamSniffer.isPlayableStreamUrl("   "))
    }
}
