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
import android.util.TypedValue
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Neon speedometer arc (270 degrees, opening at the bottom) with a glow, used for the FPS
 * hero gauge. Always a true circle regardless of the container size.
 *
 * API is kept compatible with the previous gauge: [setGauge] + [setGaugeColor].
 */
class CircularGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var labelText: String = "FPS"
    private var valueText: String = "—"
    private var unitText: String = "FPS"
    private var progressPercent: Float = 0f

    private var colorStart: Int = 0xFF1DF58C.toInt()
    private var colorEnd: Int = 0xFF19C8FF.toInt()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xFF10262B.toInt()
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val innerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x2219C8FF
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val bounds = RectF()
    private var animator: ValueAnimator? = null
    private var radius = 0f
    private var centerX = 0f
    private var centerY = 0f
    private var gradient: SweepGradient? = null

    /** Single-colour setter kept for older call sites; sets both gradient ends. */
    fun setGaugeColor(color: Int) {
        colorStart = color
        colorEnd = color
        rebuildShader()
        invalidate()
    }

    fun setGaugeColors(start: Int, end: Int) {
        colorStart = start
        colorEnd = end
        rebuildShader()
        invalidate()
    }

    fun setUnit(unit: String) {
        unitText = unit
        invalidate()
    }

    fun setGauge(label: String, value: String, percent: Float) {
        labelText = label
        valueText = value
        val clamped = percent.coerceIn(0f, 100f)

        if (kotlin.math.abs(progressPercent - clamped) < 0.5f) {
            progressPercent = clamped
            invalidate()
            return
        }

        animator?.cancel()
        animator = ValueAnimator.ofFloat(progressPercent, clamped).apply {
            duration = 350
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                progressPercent = it.animatedValue as Float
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
        val stroke = (minOf(w, h) * 0.085f).coerceAtLeast(dp(6f))
        trackPaint.strokeWidth = stroke
        arcPaint.strokeWidth = stroke
        glowPaint.strokeWidth = stroke * 1.9f
        innerRingPaint.strokeWidth = dp(1f)
        val diameter = (minOf(w, h) - stroke * 1.9f - dp(2f)).coerceAtLeast(0f)
        radius = diameter / 2f
        centerX = w / 2f
        centerY = h / 2f
        bounds.set(centerX - radius, centerY - radius, centerX + radius, centerY + radius)
        rebuildShader()
    }

    private fun rebuildShader() {
        if (radius <= 0f) return
        // Gradient runs over the 270 degree sweep; the remaining quarter repeats the end colour.
        gradient = SweepGradient(
            centerX, centerY,
            intArrayOf(colorStart, colorEnd, colorEnd),
            floatArrayOf(0f, 0.75f, 1f),
        )
        arcPaint.shader = gradient
        glowPaint.shader = gradient
        glowPaint.alpha = 60
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (radius <= 0f) return

        canvas.save()
        canvas.rotate(135f, centerX, centerY)
        canvas.drawArc(bounds, 0f, 270f, false, trackPaint)
        val sweep = progressPercent / 100f * 270f
        if (sweep > 0.5f) {
            canvas.drawArc(bounds, 0f, sweep, false, glowPaint)
            canvas.drawArc(bounds, 0f, sweep, false, arcPaint)
        }
        canvas.restore()

        canvas.drawCircle(centerX, centerY, radius - trackPaint.strokeWidth * 1.15f, innerRingPaint)

        val unit = radius * 2f
        labelPaint.textSize = unit * 0.115f
        valuePaint.textSize = unit * 0.30f
        unitPaint.textSize = unit * 0.125f
        unitPaint.color = colorStart

        val showLabel = labelText.isNotEmpty()
        labelPaint.color = 0xFFEAF2FF.toInt()
        if (showLabel) canvas.drawText(labelText, centerX, centerY - unit * 0.17f, labelPaint)
        canvas.drawText(valueText, centerX, centerY + unit * 0.12f, valuePaint)
        if (unitText.isNotEmpty()) canvas.drawText(unitText, centerX, centerY + unit * 0.29f, unitPaint)
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density
    @Suppress("unused")
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
}
