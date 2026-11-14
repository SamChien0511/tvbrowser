package com.tvbrowser.cursor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CursorPhysicsTest {

    @Test
    fun `acceleration ramps up from base speed to max speed`() {
        val initial = CursorPhysics.speedForHoldDuration(0L)
        val mid = CursorPhysics.speedForHoldDuration(325L)
        val max = CursorPhysics.speedForHoldDuration(1000L)

        assertEquals(CursorPhysics.BASE_SPEED_PX_PER_SEC, initial, 0.01f)
        assertTrue(mid > initial && mid < max)
        assertEquals(CursorPhysics.MAX_SPEED_PX_PER_SEC, max, 0.01f)
    }

    @Test
    fun `clamps cursor within viewport bounds`() {
        val topLeft = CursorPhysics.step(
            currentX = 2f,
            currentY = 2f,
            dirX = -1,
            dirY = -1,
            holdMs = 500L,
            deltaMs = 50L,
            viewportWidth = 1920,
            viewportHeight = 1080
        )
        assertEquals(0f, topLeft.nextX, 0.01f)
        assertEquals(0f, topLeft.nextY, 0.01f)

        val bottomRight = CursorPhysics.step(
            currentX = 1918f,
            currentY = 1078f,
            dirX = 1,
            dirY = 1,
            holdMs = 500L,
            deltaMs = 50L,
            viewportWidth = 1920,
            viewportHeight = 1080
        )
        assertEquals(1919f, bottomRight.nextX, 0.01f)
        assertEquals(1079f, bottomRight.nextY, 0.01f)
    }

    @Test
    fun `triggers edge auto scroll when pushing against viewport edge`() {
        val scrollDown = CursorPhysics.step(
            currentX = 960f,
            currentY = 1060f,
            dirX = 0,
            dirY = 1,
            holdMs = 200L,
            deltaMs = 16L,
            viewportWidth = 1920,
            viewportHeight = 1080
        )
        assertTrue(scrollDown.scrollDy > 0)
        assertEquals(0, scrollDown.scrollDx)

        val scrollUp = CursorPhysics.step(
            currentX = 960f,
            currentY = 10f,
            dirX = 0,
            dirY = -1,
            holdMs = 200L,
            deltaMs = 16L,
            viewportWidth = 1920,
            viewportHeight = 1080
        )
        assertTrue(scrollUp.scrollDy < 0)
    }
}
