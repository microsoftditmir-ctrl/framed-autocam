package com.framed.autocam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs

class FramingOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val d = resources.displayMetrics.density

    private var subject: PointF? = null
    private var target: PointF? = null
    private var locked = false
    private var progress = 0f
    private var hint = "Tap AUTO FRAME to find the best shot"
    private var roll = 0f

    private var focusX = -1f
    private var focusY = -1f
    private var focusUntil = 0L

    var showGrid = true
        set(value) { field = value; invalidate() }

    /** Tap to focus: pixel coordinates. */
    var onTap: ((Float, Float) -> Unit)? = null
    /** Pinch to zoom: multiplicative scale factor per gesture step. */
    var onPinch: ((Float) -> Unit)? = null

    private var pinched = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                pinched = true
                onPinch?.invoke(detector.scaleFactor)
                return true
            }
        }
    )

    private val gold = Color.parseColor("#F5C542")
    private val green = Color.parseColor("#4ADE80")

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#44FFFFFF"); style = Paint.Style.STROKE; strokeWidth = 1.2f * d
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f * d
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.FILL
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2f * d
        strokeCap = Paint.Cap.ROUND
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = green; style = Paint.Style.STROKE; strokeWidth = 5f * d
        strokeCap = Paint.Cap.ROUND
    }
    private val levelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * d; strokeCap = Paint.Cap.ROUND
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#99000000"); style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 15f * d; textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    fun update(subject: PointF?, target: PointF?, locked: Boolean, progress: Float, hint: String) {
        this.subject = subject
        this.target = target
        this.locked = locked
        this.progress = progress
        this.hint = hint
        invalidate()
    }

    fun setRoll(degrees: Float) {
        roll = degrees
        invalidate()
    }

    fun showFocus(x: Float, y: Float) {
        focusX = x
        focusY = y
        focusUntil = SystemClock.uptimeMillis() + 900L
        invalidate()
        postInvalidateDelayed(950L)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        if (showGrid) {
            canvas.drawLine(w / 3f, 0f, w / 3f, h, gridPaint)
            canvas.drawLine(2f * w / 3f, 0f, 2f * w / 3f, h, gridPaint)
            canvas.drawLine(0f, h / 3f, w, h / 3f, gridPaint)
            canvas.drawLine(0f, 2f * h / 3f, w, 2f * h / 3f, gridPaint)
        }

        // level indicator: a short horizon line that turns green when the phone is level
        if (abs(roll) < 25f) {
            levelPaint.color = if (abs(roll) < 1.5f) green else Color.parseColor("#CCFFFFFF")
            val cx = w / 2f
            val cy = h / 2f
            canvas.save()
            canvas.rotate(roll, cx, cy)
            canvas.drawLine(cx - 70f * d, cy, cx - 24f * d, cy, levelPaint)
            canvas.drawLine(cx + 24f * d, cy, cx + 70f * d, cy, levelPaint)
            canvas.restore()
        }

        val t = target
        val s = subject
        if (t != null) {
            val tx = t.x * w
            val ty = t.y * h
            ringPaint.color = if (locked) green else gold
            if (s != null && !locked) {
                canvas.drawLine(s.x * w, s.y * h, tx, ty, linePaint)
            }
            canvas.drawCircle(tx, ty, 22f * d, ringPaint)
            if (s != null) canvas.drawCircle(s.x * w, s.y * h, 6f * d, dotPaint)
            if (progress > 0f) {
                val r = 30f * d
                canvas.drawArc(RectF(tx - r, ty - r, tx + r, ty + r), -90f, 360f * progress, false, arcPaint)
            }
        }

        if (SystemClock.uptimeMillis() < focusUntil) {
            ringPaint.color = Color.WHITE
            canvas.drawCircle(focusX, focusY, 34f * d, ringPaint)
        }

        val tw = textPaint.measureText(hint)
        val cy = 64f * d
        val pad = 14f * d
        val rect = RectF(w / 2f - tw / 2f - pad, cy - 24f * d, w / 2f + tw / 2f + pad, cy + 12f * d)
        canvas.drawRoundRect(rect, 18f * d, 18f * d, pillPaint)
        canvas.drawText(hint, w / 2f, cy, textPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> pinched = false
            MotionEvent.ACTION_UP -> {
                if (!pinched && !scaleDetector.isInProgress) {
                    performClick()
                    onTap?.invoke(event.x, event.y)
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
