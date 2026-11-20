package com.tvbrowser.cursor

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View

/**
 * Pure physics/math for D-pad cursor acceleration, viewport clamping, and edge auto-scroll.
 */
object CursorPhysics {
    const val BASE_SPEED_PX_PER_SEC = 360f
    const val MAX_SPEED_PX_PER_SEC = 1350f
    const val ACCEL_RAMP_MS = 650f
    const val EDGE_MARGIN_PX = 64f
    const val SCROLL_SPEED_PX_PER_SEC = 900f

    data class StepResult(
        val nextX: Float,
        val nextY: Float,
        val scrollDx: Int,
        val scrollDy: Int
    )

    fun speedForHoldDuration(holdMs: Long): Float {
        val t = (holdMs.coerceAtLeast(0L).toFloat() / ACCEL_RAMP_MS).coerceIn(0f, 1f)
        // Smooth quadratic ease-in acceleration
        val eased = t * t
        return BASE_SPEED_PX_PER_SEC + (MAX_SPEED_PX_PER_SEC - BASE_SPEED_PX_PER_SEC) * eased
    }

    fun step(
        currentX: Float,
        currentY: Float,
        dirX: Int,
        dirY: Int,
        holdMs: Long,
        deltaMs: Long,
        viewportWidth: Int,
        viewportHeight: Int
    ): StepResult {
        if (viewportWidth <= 0 || viewportHeight <= 0 || deltaMs <= 0L) {
            return StepResult(currentX, currentY, 0, 0)
        }

        val dtSec = deltaMs.toFloat() / 1000f
        val speed = speedForHoldDuration(holdMs)
        val rawX = currentX + dirX * speed * dtSec
        val rawY = currentY + dirY * speed * dtSec

        val maxX = (viewportWidth - 1).coerceAtLeast(0).toFloat()
        val maxY = (viewportHeight - 1).coerceAtLeast(0).toFloat()

        val clampedX = rawX.coerceIn(0f, maxX)
        val clampedY = rawY.coerceIn(0f, maxY)

        val scrollStep = (SCROLL_SPEED_PX_PER_SEC * dtSec).toInt().coerceAtLeast(1)
        val scrollDx = when {
            dirX < 0 && clampedX <= EDGE_MARGIN_PX -> -scrollStep
            dirX > 0 && clampedX >= maxX - EDGE_MARGIN_PX -> scrollStep
            else -> 0
        }
        val scrollDy = when {
            dirY < 0 && clampedY <= EDGE_MARGIN_PX -> -scrollStep
            dirY > 0 && clampedY >= maxY - EDGE_MARGIN_PX -> scrollStep
            else -> 0
        }

        return StepResult(clampedX, clampedY, scrollDx, scrollDy)
    }
}

/**
 * Converts Android TV D-pad events into a smooth virtual mouse cursor with acceleration,
 * edge auto-scroll, MotionEvent click synthesis, and Cursor / Native-Focus mode toggling.
 */
class DpadCursorController(
    private val targetView: View,
    private val cursorOverlay: CursorOverlayView,
    private val onModeChanged: ((NavigationMode) -> Unit)? = null
) {

    enum class NavigationMode {
        CURSOR,
        NATIVE_FOCUS
    }

    var mode: NavigationMode = NavigationMode.CURSOR
        private set

    private var viewportWidth: Int = 0
    private var viewportHeight: Int = 0
    private var cursorX: Float = 0f
    private var cursorY: Float = 0f
    private var initializedPosition: Boolean = false

    private var dirX: Int = 0
    private var dirY: Int = 0
    private var holdStartTimeMs: Long = 0L
    private var lastTickTimeMs: Long = 0L
    private var lastHoverTimeMs: Long = 0L
    private var isTicking: Boolean = false
    private var clickDownTimeMs: Long = 0L

    private val handler = Handler(Looper.getMainLooper())
    private val frameIntervalMs = 16L

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!isTicking || mode != NavigationMode.CURSOR || (dirX == 0 && dirY == 0)) {
                isTicking = false
                return
            }

            val now = SystemClock.uptimeMillis()
            val deltaMs = (now - lastTickTimeMs).coerceIn(1L, 64L)
            val holdMs = (now - holdStartTimeMs).coerceAtLeast(0L)
            lastTickTimeMs = now

            val result = CursorPhysics.step(
                currentX = cursorX,
                currentY = cursorY,
                dirX = dirX,
                dirY = dirY,
                holdMs = holdMs,
                deltaMs = deltaMs,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight
            )

            if (result.nextX != cursorX || result.nextY != cursorY) {
                cursorX = result.nextX
                cursorY = result.nextY
                cursorOverlay.setCursorPosition(cursorX, cursorY)
                if (now - lastHoverTimeMs >= 80L) {
                    lastHoverTimeMs = now
                    dispatchHoverEvent(cursorX, cursorY, now)
                }
            }

            if (result.scrollDx != 0 || result.scrollDy != 0) {
                targetView.scrollBy(result.scrollDx, result.scrollDy)
            }

            handler.postDelayed(this, frameIntervalMs)
        }
    }

    fun setViewportSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        viewportWidth = width
        viewportHeight = height
        if (!initializedPosition) {
            cursorX = width / 2f
            cursorY = height / 2f
            initializedPosition = true
        } else {
            cursorX = cursorX.coerceIn(0f, (width - 1).toFloat())
            cursorY = cursorY.coerceIn(0f, (height - 1).toFloat())
        }
        cursorOverlay.setCursorPosition(cursorX, cursorY)
    }

    fun setMode(newMode: NavigationMode) {
        if (mode == newMode) return
        mode = newMode
        stopMovement()
        cursorOverlay.setCursorPressed(false)
        cursorOverlay.setCursorVisible(newMode == NavigationMode.CURSOR)
        onModeChanged?.invoke(newMode)
    }

    fun toggleMode(): NavigationMode {
        val next = if (mode == NavigationMode.CURSOR) {
            NavigationMode.NATIVE_FOCUS
        } else {
            NavigationMode.CURSOR
        }
        setMode(next)
        return next
    }

    /**
     * Handles D-pad key events when in CURSOR mode.
     * Returns true if consumed, false if Android native focus should handle the key.
     */
    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (mode != NavigationMode.CURSOR) return false

        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN -> handleDirectionKey(event)

            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER -> handleClickKey(event)

            else -> false
        }
    }

    fun release() {
        stopMovement()
        cursorOverlay.setCursorPressed(false)
    }

    private fun handleDirectionKey(event: KeyEvent): Boolean {
        val isDown = event.action == KeyEvent.ACTION_DOWN
        val isUp = event.action == KeyEvent.ACTION_UP
        if (!isDown && !isUp) return false

        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> dirX = if (isDown) -1 else if (dirX == -1) 0 else dirX
            KeyEvent.KEYCODE_DPAD_RIGHT -> dirX = if (isDown) 1 else if (dirX == 1) 0 else dirX
            KeyEvent.KEYCODE_DPAD_UP -> dirY = if (isDown) -1 else if (dirY == -1) 0 else dirY
            KeyEvent.KEYCODE_DPAD_DOWN -> dirY = if (isDown) 1 else if (dirY == 1) 0 else dirY
        }

        if (dirX != 0 || dirY != 0) {
            if (!isTicking) {
                val now = SystemClock.uptimeMillis()
                holdStartTimeMs = now
                lastTickTimeMs = now
                isTicking = true
                handler.post(tickRunnable)
            }
        } else {
            stopMovement()
        }
        return true
    }

    private fun handleClickKey(event: KeyEvent): Boolean {
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    clickDownTimeMs = SystemClock.uptimeMillis()
                    cursorOverlay.setCursorPressed(true)
                    dispatchTouchEvent(MotionEvent.ACTION_DOWN, clickDownTimeMs, clickDownTimeMs)
                }
                return true
            }
            KeyEvent.ACTION_UP -> {
                val now = SystemClock.uptimeMillis()
                cursorOverlay.setCursorPressed(false)
                val downTime = if (clickDownTimeMs > 0L) clickDownTimeMs else now
                dispatchTouchEvent(MotionEvent.ACTION_UP, downTime, now)
                clickDownTimeMs = 0L
                return true
            }
        }
        return false
    }

    private fun stopMovement() {
        dirX = 0
        dirY = 0
        isTicking = false
        handler.removeCallbacks(tickRunnable)
    }

    private fun dispatchTouchEvent(action: Int, downTime: Long, eventTime: Long) {
        val motionEvent = MotionEvent.obtain(downTime, eventTime, action, cursorX, cursorY, 0)
        motionEvent.source = InputDevice.SOURCE_TOUCHSCREEN
        targetView.dispatchTouchEvent(motionEvent)
        motionEvent.recycle()
    }

    private fun dispatchHoverEvent(x: Float, y: Float, eventTime: Long) {
        val hoverEvent = MotionEvent.obtain(eventTime, eventTime, MotionEvent.ACTION_HOVER_MOVE, x, y, 0)
        hoverEvent.source = InputDevice.SOURCE_MOUSE
        targetView.dispatchGenericMotionEvent(hoverEvent)
        hoverEvent.recycle()
    }
}
