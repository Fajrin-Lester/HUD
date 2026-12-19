package com.droidperf.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.droidperf.R

/**
 * Two-line live graph (download / upload) for the Network card.
 *
 * Kept deliberately cheap: fixed-size float ring, two reused [Path]s and [Paint]s, nothing is
 * allocated while drawing, and it only invalidates when a new sample arrives (about once a second
 * and only while the Monitor screen is visible).
 */
class NetSparkView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val down = FloatArray(CAPACITY)
    private val up = FloatArray(CAPACITY)
    private var count = 0

    private val density = resources.displayMetrics.density
    private val downPath = Path()
    private val upPath = Path()

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x22FFFFFF
        strokeWidth = density
        style = Paint.Style.STROKE
    }
    private val downPaint = linePaint(ContextCompat.getColor(context, R.color.accent_cyan))
    private val upPaint = linePaint(ContextCompat.getColor(context, R.color.accent_purple))

    private fun linePaint(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** A null counter (warm-up / unsupported) is drawn as zero so the time axis never stalls. */
    fun addSample(downBps: Long?, upBps: Long?) {
        if (count == CAPACITY) {
            System.arraycopy(down, 1, down, 0, CAPACITY - 1)
            System.arraycopy(up, 1, up, 0, CAPACITY - 1)
            count--
        }
        down[count] = (downBps ?: 0L).toFloat()
        up[count] = (upBps ?: 0L).toFloat()
        count++
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val pad = 2f * density
        val top = pad
        val bottom = h - pad
        canvas.drawLine(0f, bottom, w, bottom, gridPaint)
        canvas.drawLine(0f, (top + bottom) / 2f, w, (top + bottom) / 2f, gridPaint)
        if (count < 2) return

        // Auto-scale to the window's peak, with a floor so idle noise does not look like traffic.
        var peak = MIN_SCALE_BPS
        for (i in 0 until count) {
            if (down[i] > peak) peak = down[i]
            if (up[i] > peak) peak = up[i]
        }
        val step = w / (CAPACITY - 1)
        val startX = w - step * (count - 1)

        downPath.rewind()
        upPath.rewind()
        for (i in 0 until count) {
            val x = startX + step * i
            val yd = bottom - (down[i] / peak) * (bottom - top)
            val yu = bottom - (up[i] / peak) * (bottom - top)
            if (i == 0) { downPath.moveTo(x, yd); upPath.moveTo(x, yu) }
            else { downPath.lineTo(x, yd); upPath.lineTo(x, yu) }
        }
        canvas.drawPath(downPath, downPaint)
        canvas.drawPath(upPath, upPaint)
    }

    private companion object {
        const val CAPACITY = 40
        const val MIN_SCALE_BPS = 50f * 1024f // 50 KB/s
    }
}
