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
import kotlin.math.max
import kotlin.math.min

class FramingOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val d = resources.displayMetrics.density

    private var subject: PointF? = null
    private var target: PointF? = null
    private var boxW = 0f
    private var boxH = 0f
    private var locked = false
    private var progress = 0f
    private var hint = "Tap AUTO FRAME to find the best shot"
    private var roll = 0f
    private var scanning = false

    private var focusX = -1f
    private var focusY = -1f
    private var focusUntil = 0L

    var showGrid = true
        set(value) { field = value; invalidate() }

    var onTap: ((Float, Float) -> Unit)? = null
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
    private val subjectBracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 3f * d
        strokeCap = Paint.Cap.ROUND
    }
    private val targetBracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4.5f * d; strokeCap = Paint.Cap.ROUND
    }
    private val scanPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CCFFFFFF"); style = Paint.Style.STROKE
        strokeWidth = 3f * d; strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.FILL
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AAFFFFFF"); style = Paint.Style.STROKE; strokeWidth = 2f * d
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

    /** boxW/boxH: size of the subject box, normalized 0..1 (0 = no box). */
    fun update(
        subject: PointF?, target: PointF?, boxW: Float, boxH: Float,
        locked: Boolean, progress: Float, hint: String
    ) {
        this.subject = subject
        this.target = target
        this.boxW = boxW
        this.boxH = boxH
        this.locked = locked
        this.progress = progress
        this.hint = hint
        invalidate()
    }

    fun setScanning(on: Boolean) {
        scanning = on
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

    private fun brackets(canvas: Canvas, r: RectF, paint: Paint) {
        val len = max(14f * d, min(r.width(), r.height()) * 0.22f)
        canvas.drawLine(r.left, r.top, r.left + len, r.top, paint)
        canvas.drawLine(r.left, r.top, r.left, r.top + len, paint)
        canvas.drawLine(r.right, r.top, r.right - len, r.top, paint)
        canvas.drawLine(r.right, r.top, r.right, r.top + len, paint)
        canvas.drawLine(r.left, r.bottom, r.left + len, r.bottom, paint)
        canvas.drawLine(r.left, r.bottom, r.left, r.bottom - len, paint)
        canvas.drawLine(r.right, r.bottom, r.right - len, r.bottom, paint)
        canvas.drawLine(r.right, r.bottom, r.right, r.bottom - len, paint)
    }

    private fun boxAround(cx: Float, cy: Float, w: Float, h: Float): RectF {
        val pad = 6f * d
        val bw = max(boxW * w, 40f * d)
        val bh = max(boxH * h, 40f * d)
        val l = (cx - bw / 2f).coerceIn(pad, max(pad, w - pad - bw))
        val t = (cy - bh / 2f).coerceIn(pad, max(pad, h - pad - bh))
        return RectF(l, t, l + bw, t + bh)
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

        // level indicator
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

        // scanning: wide frame brackets while it looks for a shot
        if (scanning && subject == null && target == null) {
            brackets(canvas, RectF(w * 0.10f, h * 0.14f, w * 0.90f, h * 0.86f), scanPaint)
        }

        val t = target
        val s = subject
        if (t != null) {
            val tx = t.x * w
            val ty = t.y * h
            val col = if (locked) green else gold
            ringPaint.color = col
            targetBracketPaint.color = col

            if (boxW > 0f && boxH > 0f) {
                // gold frame = where the subject should end up
                brackets(canvas, boxAround(tx, ty, w, h), targetBracketPaint)
            }
            if (s != null && !locked) {
                canvas.drawLine(s.x * w, s.y * h, tx, ty, linePaint)
            }
            canvas.drawCircle(tx, ty, 14f * d, ringPaint)
            if (progress > 0f) {
                val r = 24f * d
                canvas.drawArc(RectF(tx - r, ty - r, tx + r, ty + r), -90f, 360f * progress, false, arcPaint)
            }
        }
        if (s != null) {
            if (boxW > 0f && boxH > 0f) {
                // white frame = what the app locked onto
                brackets(canvas, boxAround(s.x * w, s.y * h, w, h), subjectBracketPaint)
            }
            canvas.drawCircle(s.x * w, s.y * h, 5f * d, dotPaint)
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
