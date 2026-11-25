package com.tvbrowser.browser

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoRemoteControlTest {

    @Test
    fun `maps media keys regardless of fullscreen state`() {
        assertEquals(
            VideoRemoteControl.VideoAction.TOGGLE_PLAY_PAUSE,
            VideoRemoteControl.mapKeyToAction(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, isInFullscreen = false)
        )
        assertEquals(
            VideoRemoteControl.VideoAction.SEEK_FORWARD,
            VideoRemoteControl.mapKeyToAction(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, isInFullscreen = false)
        )
        assertEquals(
            VideoRemoteControl.VideoAction.SEEK_BACKWARD,
            VideoRemoteControl.mapKeyToAction(KeyEvent.KEYCODE_MEDIA_REWIND, isInFullscreen = true)
        )
    }

    @Test
    fun `maps dpad left right and back only when in fullscreen`() {
        assertEquals(
            VideoRemoteControl.VideoAction.NONE,
            VideoRemoteControl.mapKeyToAction(KeyEvent.KEYCODE_DPAD_RIGHT, isInFullscreen = false)
        )
        assertEquals(
            VideoRemoteControl.VideoAction.SEEK_FORWARD,
            VideoRemoteControl.mapKeyToAction(KeyEvent.KEYCODE_DPAD_RIGHT, isInFullscreen = true)
        )
        assertEquals(
            VideoRemoteControl.VideoAction.SEEK_BACKWARD,
            VideoRemoteControl.mapKeyToAction(KeyEvent.KEYCODE_DPAD_LEFT, isInFullscreen = true)
        )
        assertEquals(
            VideoRemoteControl.VideoAction.EXIT_FULLSCREEN,
            VideoRemoteControl.mapKeyToAction(KeyEvent.KEYCODE_BACK, isInFullscreen = true)
        )
        assertEquals(
            VideoRemoteControl.VideoAction.NONE,
            VideoRemoteControl.mapKeyToAction(KeyEvent.KEYCODE_BACK, isInFullscreen = false)
        )
    }

    @Test
    fun `generates valid play pause and seek scripts`() {
        val toggleJs = VideoRemoteControl.buildPlayPauseScript(null)
        assertTrue(toggleJs.contains("v.paused"))
        assertTrue(toggleJs.contains("v.play()"))
        assertTrue(toggleJs.contains("v.pause()"))
        assertTrue(toggleJs.contains("return true"))
        assertTrue(toggleJs.contains("return false"))

        val autoFsJs = VideoRemoteControl.buildAutoFullscreenScript()
        assertTrue(autoFsJs.contains("addEventListener('load'"))
        assertTrue(autoFsJs.contains("requestFullscreen"))

        val seekJs = VideoRemoteControl.buildSeekScript(10)
        assertTrue(seekJs.contains("v.currentTime + (10)"))
    }

    @Test
    fun `generates query state seekTo playbackRate and hideWebControls scripts`() {
        val queryJs = VideoRemoteControl.buildQueryStateScript()
        assertTrue(queryJs.contains("currentTime"))
        assertTrue(queryJs.contains("duration"))
        assertTrue(queryJs.contains("paused"))
        assertTrue(queryJs.contains("playbackRate"))
        assertTrue(queryJs.contains("bufferedEnd"))

        val seekToJs = VideoRemoteControl.buildSeekToScript(125.5)
        assertTrue(seekToJs.contains("125.5"))

        val rateJs = VideoRemoteControl.buildSetPlaybackRateScript(1.5)
        assertTrue(rateJs.contains("v.playbackRate = 1.5"))

        val hideJs = VideoRemoteControl.buildHideWebControlsScript()
        assertTrue(hideJs.contains("__tvb_hide_controls"))
        assertTrue(hideJs.contains("-webkit-media-controls"))

        val showJs = VideoRemoteControl.buildShowWebControlsScript()
        assertTrue(showJs.contains("__tvb_hide_controls"))
        assertTrue(showJs.contains("removeChild"))

        val findTargetJs = VideoRemoteControl.buildFindFullscreenTargetScript()
        assertTrue(findTargetJs.contains(".art-control-fullscreen:not(.art-control-fullscreenWeb)"))
        assertTrue(findTargetJs.contains("fullscreenweb"))
        assertTrue(findTargetJs.contains("full-in-icon"))
        assertTrue(findTargetJs.contains(".dplayer-full-icon"))
        assertTrue(findTargetJs.contains(".vjs-fullscreen-control"))
        assertTrue(findTargetJs.contains("innerWidth"))

        val fallbackStreamJs = VideoRemoteControl.buildFindStreamUrlFallbackScript()
        assertTrue(fallbackStreamJs.contains("currentSrc"))
        assertTrue(fallbackStreamJs.contains("getEntriesByType"))

        val enterFsJs = VideoRemoteControl.buildEnterFullscreenScript()
        assertTrue(enterFsJs.contains("requestFullscreen"))
        assertTrue(enterFsJs.contains("webkitEnterFullscreen"))

        val pauseGetJs = VideoRemoteControl.buildPauseAndGetTimeScript()
        assertTrue(pauseGetJs.contains("v.pause()"))
        assertTrue(pauseGetJs.contains("v.currentTime"))

        val syncJs = VideoRemoteControl.buildSyncTimeScript(42.5, resume = true)
        assertTrue(syncJs.contains("42.5"))
        assertTrue(syncJs.contains("v.play()"))

        val blurJs = VideoRemoteControl.buildBlurActiveElementScript()
        assertTrue(blurJs.contains("activeElement"))
        assertTrue(blurJs.contains("blur"))
    }

    @Test
    fun `cycles playback speed in expected order`() {
        assertEquals(1.25, VideoRemoteControl.nextPlaybackRate(1.0), 0.001)
        assertEquals(1.5, VideoRemoteControl.nextPlaybackRate(1.25), 0.001)
        assertEquals(2.0, VideoRemoteControl.nextPlaybackRate(1.5), 0.001)
        assertEquals(0.75, VideoRemoteControl.nextPlaybackRate(2.0), 0.001)
        assertEquals(1.0, VideoRemoteControl.nextPlaybackRate(0.75), 0.001)
    }
}
