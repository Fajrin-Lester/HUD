package com.droidperf.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.droidperf.R
import kotlin.math.ceil
import kotlin.math.max

/**
 * Lightweight FPS history chart. It performs no polling; MainActivity feeds repository
 * samples. [capacity] controls the time window (1 sample per UI tick, i.e. ~1 per second).
 * [sparkline] draws only the glowing line (used inside the hero card).
 */
class FpsHistoryView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val samples = ArrayDeque<Float>()
    private var capacity = 60
    private var sparkline = false

    private val green = ContextCompat.getColor(context, R.color.accent_green)

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = green
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = green
        alpha = 50
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = 0x3319C8FF
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF0F6FF.toInt()
        textSize = 12f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.RIGHT
    }
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.on_surface_muted)
        textSize = 11f * resources.displayMetrics.scaledDensity
    }
    private val plot = RectF()

    fun setCapacity(newCapacity: Int) {
        capacity = newCapacity.coerceAtLeast(10)
        while (samples.size > capacity) samples.removeFirst()
        invalidate()
    }

    fun setSparkline(enabled: Boolean) {
        sparkline = enabled
        linePaint.strokeWidth = (if (enabled) 2f else 2.6f) * density
        glowPaint.strokeWidth = (if (enabled) 5f else 7f) * density
        invalidate()
    }

    fun clear() {
        samples.clear()
        invalidate()
    }

    fun addSample(fps: Float?) {
        if (fps != null && fps.isFinite() && fps >= 0f) {
            while (samples.size >= capacity) samples.removeFirst()
            samples.addLast(fps.coerceAtMost(360f))
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (sparkline) {
            plot.set(0f, 2f * density, width.toFloat(), height - 2f * density)
        } else {
            plot.set(44f * density, 8f * density, width - 6f * density, height - 8f * density)
        }
        if (plot.width() <= 0f || plot.height() <= 0f) return

        // Clean axis like 120 / 60 / 0 instead of the raw peak (e.g. 125 / 62); only a real
        // high-refresh game (>126 fps) moves the top to the next multiple of 30.
        val rawMax = samples.maxOrNull() ?: 120f
        val maxFps = if (rawMax <= 126f) 120f else ceil(rawMax / 30f) * 30f

        if (!sparkline) {
            // Horizontal grid + vertical dividers, labels 0 / 60 / 120.
            for (i in 0..2) {
                val y = plot.top + plot.height() * i / 2f
                canvas.drawLine(plot.left, y, plot.right, y, gridPaint)
            }
            for (i in 0..4) {
                val x = plot.left + plot.width() * i / 4f
                canvas.drawLine(x, plot.top, x, plot.bottom, gridPaint)
            }
            val mid = (maxFps / 2f).toInt()
            canvas.drawText(maxFps.toInt().toString(), plot.left - 8f * density, plot.top + 5f * density, labelPaint)
            canvas.drawText(mid.toString(), plot.left - 8f * density, plot.centerY() + 5f * density, labelPaint)
            canvas.drawText("0", plot.left - 8f * density, plot.bottom + 4f * density, labelPaint)
        }

        if (samples.size < 2) {
            if (!sparkline) {
                canvas.drawText("Mengumpulkan data FPS…", plot.left + 10f * density, plot.centerY() - 14f * density, emptyPaint)
            }
            return
        }

        // Reused Path objects and a cached gradient keep onDraw allocation-free (it runs every tick).
        val n = samples.size
        val step = plot.width() / (capacity - 1).coerceAtLeast(1)
        val startX = plot.right - step * (n - 1)
        val h = plot.height()
        val bottom = plot.bottom

        fun px(i: Int) = startX + step * i
        // The tiny gauge sparkline is decoration: average 3 neighbours and lift the baseline so a
        // 60 fps dip reads as a ripple (like the design) instead of a spike through the gauge.
        fun level(i: Int): Float {
            if (!sparkline) return samples[i] / maxFps
            var sum = 0f; var c = 0
            for (k in i - 1..i + 1) if (k in 0 until n) { sum += samples[k]; c++ }
            return 0.25f + 0.75f * (sum / c / maxFps).coerceIn(0f, 1f)
        }
        fun py(i: Int) = bottom - level(i).coerceIn(0f, 1f) * h

        linePath.rewind()
        linePath.moveTo(px(0), py(0))
        for (i in 1 until n) {
            val prevX = px(i - 1); val prevY = py(i - 1)
            val mx = (prevX + px(i)) / 2f
            val my = (prevY + py(i)) / 2f
            if (i == 1) linePath.lineTo(mx, my) else linePath.quadTo(prevX, prevY, mx, my)
        }
        linePath.lineTo(px(n - 1), py(n - 1))

        if (!sparkline) {
            fillPath.set(linePath)
            fillPath.lineTo(px(n - 1), bottom)
            fillPath.lineTo(px(0), bottom)
            fillPath.close()
            if (fillShader == null || fillShaderTop != plot.top || fillShaderBottom != bottom) {
                fillShader = LinearGradient(
                    0f, plot.top, 0f, bottom,
                    0x771DF58C, 0x0A1DF58C, Shader.TileMode.CLAMP,
                )
                fillShaderTop = plot.top
                fillShaderBottom = bottom
                fillPaint.shader = fillShader
            }
            canvas.drawPath(fillPath, fillPaint)
        }
        canvas.drawPath(linePath, glowPaint)
        canvas.drawPath(linePath, linePaint)
    }

    private val linePath = Path()
    private val fillPath = Path()
    private var fillShader: LinearGradient? = null
    private var fillShaderTop = 0f
    private var fillShaderBottom = 0f
}
