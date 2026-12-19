package com.droidperf.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator

/** Full donut ring with a centered label (battery / storage). */
class RingProgressView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var percent = 0f
    private var centerText = "—"
    private var colorStart = 0xFF1DF58C.toInt()
    private var colorEnd = 0xFF19C8FF.toInt()
    private var trackColor = 0xFF123226.toInt()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private var animator: ValueAnimator? = null

    fun setColors(start: Int, end: Int, track: Int) {
        colorStart = start
        colorEnd = end
        trackColor = track
        updateShader()
        invalidate()
    }

    fun setRing(percentValue: Float, text: String) {
        centerText = text
        val target = percentValue.coerceIn(0f, 100f)
        if (kotlin.math.abs(percent - target) < 0.5f) {
            percent = target
            invalidate()
            return
        }
        animator?.cancel()
        animator = ValueAnimator.ofFloat(percent, target).apply {
            duration = 400
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                percent = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val size = minOf(w, h).toFloat()
        val stroke = size * 0.11f
        trackPaint.strokeWidth = stroke
        arcPaint.strokeWidth = stroke
        glowPaint.strokeWidth = stroke * 1.8f
        val r = (size - stroke * 1.8f) / 2f
        rect.set(w / 2f - r, h / 2f - r, w / 2f + r, h / 2f + r)
        updateShader()
    }

    private fun updateShader() {
        val cx = width / 2f
        val cy = height / 2f
        if (width == 0) return
        val shader = SweepGradient(cx, cy, intArrayOf(colorStart, colorEnd, colorStart), floatArrayOf(0f, 0.6f, 1f))
        arcPaint.shader = shader
        glowPaint.shader = shader
        glowPaint.alpha = 55
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (rect.width() <= 0f) return
        val cx = width / 2f
        val cy = height / 2f
        trackPaint.color = trackColor
        canvas.drawArc(rect, 0f, 360f, false, trackPaint)
        val sweep = percent / 100f * 360f
        if (sweep > 0.5f) {
            canvas.save()
            canvas.rotate(-90f, cx, cy)
            canvas.drawArc(rect, 0f, sweep, false, glowPaint)
            canvas.drawArc(rect, 0f, sweep, false, arcPaint)
            canvas.restore()
        }
        textPaint.textSize = rect.width() * 0.30f
        canvas.drawText(centerText, cx, cy + textPaint.textSize * 0.35f, textPaint)
    }
}
