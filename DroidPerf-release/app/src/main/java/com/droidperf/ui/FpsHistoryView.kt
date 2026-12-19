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

        val maxFps = max(120f, samples.maxOrNull() ?: 120f)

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

        val values = samples.toList()
        val step = plot.width() / (capacity - 1).coerceAtLeast(1)
        val startX = plot.right - step * (values.size - 1)
        val pts = values.mapIndexed { i, v ->
            val x = startX + step * i
            val y = plot.bottom - (v / maxFps).coerceIn(0f, 1f) * plot.height()
            x to y
        }

        // Smooth the line with quadratic midpoints.
        val line = Path()
        line.moveTo(pts[0].first, pts[0].second)
        for (i in 1 until pts.size) {
            val (px, py) = pts[i - 1]
            val (cx, cy) = pts[i]
            val mx = (px + cx) / 2f
            val my = (py + cy) / 2f
            if (i == 1) line.lineTo(mx, my) else line.quadTo(px, py, mx, my)
        }
        line.lineTo(pts.last().first, pts.last().second)

        if (!sparkline) {
            val fill = Path(line)
            fill.lineTo(pts.last().first, plot.bottom)
            fill.lineTo(pts.first().first, plot.bottom)
            fill.close()
            fillPaint.shader = LinearGradient(
                0f, plot.top, 0f, plot.bottom,
                0x771DF58C, 0x0A1DF58C, Shader.TileMode.CLAMP,
            )
            canvas.drawPath(fill, fillPaint)
        }
        canvas.drawPath(line, glowPaint)
        canvas.drawPath(line, linePaint)
    }
}
