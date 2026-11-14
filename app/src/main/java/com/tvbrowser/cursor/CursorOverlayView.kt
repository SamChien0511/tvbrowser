package com.tvbrowser.cursor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/**
 * Transparent overlay View that renders the virtual TV mouse cursor on top of the WebView.
 * Never steals focus or intercepts touch/key events.
 */
class CursorOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var cursorX: Float = 0f
    private var cursorY: Float = 0f
    private var cursorVisible: Boolean = true
    private var cursorPressed: Boolean = false

    private val density = resources.displayMetrics.density
    private val pointerSize = 20f * density
    private val ringRadius = 11f * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1E293B")
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeJoin = Paint.Join.ROUND
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#60A5FA")
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }

    private val pointerPath = Path()

    init {
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setCursorPosition(x: Float, y: Float) {
        cursorX = x
        cursorY = y
        if (cursorVisible) {
            invalidate()
        }
    }

    fun setCursorVisible(visible: Boolean) {
        if (cursorVisible == visible) return
        cursorVisible = visible
        visibility = if (visible) VISIBLE else GONE
        invalidate()
    }

    fun setCursorPressed(pressed: Boolean) {
        if (cursorPressed == pressed) return
        cursorPressed = pressed
        invalidate()
    }

    fun getCursorX(): Float = cursorX

    fun getCursorY(): Float = cursorY

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!cursorVisible) return

        canvas.save()
        canvas.translate(cursorX, cursorY)

        if (cursorPressed) {
            canvas.scale(0.86f, 0.86f)
            ringPaint.alpha = 230
            canvas.drawCircle(0f, 0f, ringRadius * 1.25f, ringPaint)
        } else {
            ringPaint.alpha = 140
            canvas.drawCircle(0f, 0f, ringRadius * 0.85f, ringPaint)
        }

        // Classic crisp pointer arrow anchored at (0, 0)
        pointerPath.reset()
        pointerPath.moveTo(0f, 0f)
        pointerPath.lineTo(0f, pointerSize)
        pointerPath.lineTo(pointerSize * 0.28f, pointerSize * 0.74f)
        pointerPath.lineTo(pointerSize * 0.48f, pointerSize * 1.1f)
        pointerPath.lineTo(pointerSize * 0.64f, pointerSize * 1.02f)
        pointerPath.lineTo(pointerSize * 0.44f, pointerSize * 0.66f)
        pointerPath.lineTo(pointerSize * 0.76f, pointerSize * 0.66f)
        pointerPath.close()

        canvas.drawPath(pointerPath, fillPaint)
        canvas.drawPath(pointerPath, strokePaint)

        canvas.restore()
    }
}
