package com.droidperf.overlay

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import com.droidperf.settings.DashTheme
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws the DASHBOARD overlay: independent rounded cards (CPU, GPU, Network, Storage, Sound,
 * Thermal, RAM) packed into 1..4 columns, styled after a PC hardware dashboard.
 *
 * Why it is light:
 *  - every Paint / Path / RectF / Matrix / shader is allocated once (shaders only on measure);
 *  - all strings arrive pre-formatted in the [DashboardModel], so drawing is pure canvas calls;
 *  - the card layout is computed in [measure] only, never per frame;
 *  - [update] reports whether anything visible changed, so identical samples cost no redraw;
 *  - history buffers are fixed-size rings and are only fed while a graph is visible;
 *  - no bitmaps and no blur.
 *
 * Dimensions are "design units" (1 unit = 1 dp at 100 % size) multiplied by [u].
 */
internal class DashboardRenderer(private val density: Float) {

    private var model = DashboardModel.EMPTY
    private var theme = DashTheme.NEON
    private var columnsSetting = 0
    private var showGraph = true
    private var textOpacity = 1f
    private var bgOpacity = 0.85f
    private var sig = Int.MIN_VALUE

    /** False when the last [update] left every drawn pixel identical, so the view can skip a frame. */
    var redrawNeeded = true
        private set

    private val baseU = density * 0.68f
    private var userScale = 1f
    private var u = baseU

    var width = 1
        private set
    var height = 1
        private set

    // ---- placed cards (filled by measure, read by draw) ---------------------------------
    private val placeType = IntArray(MAX_CARDS)
    private val placeX = FloatArray(MAX_CARDS)
    private val placeY = FloatArray(MAX_CARDS)
    private val placeH = FloatArray(MAX_CARDS)
    private var placeCount = 0
    private val colY = FloatArray(4)

    private val netDown = History(HIST_SIZE)
    private val netUp = History(HIST_SIZE)

    private val tfBold = Typeface.create("sans-serif", Typeface.BOLD)
    private val tfMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private fun textPaint(tf: Typeface) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = tf
        fontFeatureSettings = "tnum" // tabular digits: values never jitter
    }

    private val pTitle = textPaint(tfBold)
    private val pSub = textPaint(tfBold)
    private val pLabel = textPaint(tfMedium)
    private val pValue = textPaint(tfBold)
    private val pBig = textPaint(tfBold)
    private val pHuge = textPaint(tfBold)
    private val pGauge = textPaint(tfBold)

    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val path = Path()
    private val labelPath = Path()
    private val shaderMatrix = Matrix()

    /** Green -> yellow -> orange -> red, wrapped around a gauge's 270-degree arc. */
    private val tempShader: SweepGradient = SweepGradient(
        0f, 0f,
        intArrayOf(0xFF2BE38A.toInt(), 0xFFE6E32B.toInt(), 0xFFFF9F1C.toInt(), 0xFFFF3B56.toInt(), 0xFFFF3B56.toInt()),
        floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
    )

    /** Unit-width gradient for bars; scaled to the filled length at draw time. */
    private var barShader: LinearGradient = buildBarShader()

    private fun buildBarShader() = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(accent1(), 0xFF2BE38A.toInt(), 0xFFE6E32B.toInt(), 0xFFFF7A1F.toInt()),
        floatArrayOf(0f, 0.4f, 0.72f, 1f),
        Shader.TileMode.CLAMP,
    )

    // ---- configuration ------------------------------------------------------------------

    /** @return true when the size of the overlay changed and the view must be re-measured. */
    fun update(m: DashboardModel, columns: Int, showGraph: Boolean, theme: DashTheme, sample: Boolean): Boolean {
        val graph = showGraph && m.net != null
        if (sample && graph) {
            val n = m.net
            if (n != null) {
                netDown.push(max(0L, n.downBps).toFloat())
                netUp.push(max(0L, n.upBps).toFloat())
            }
        }
        val newSig = (((m.layoutSignature() * 31 + columns.coerceIn(0, 4)) * 31 +
            (if (showGraph) 1 else 0)) * 31) + theme.ordinal
        val sizeChanged = newSig != sig
        redrawNeeded = sizeChanged || m != this.model || (sample && graph)
        sig = newSig
        this.model = m
        this.columnsSetting = columns.coerceIn(0, 4)
        this.showGraph = showGraph
        this.theme = theme
        return sizeChanged
    }

    /** @return true when the size-affecting scale changed. */
    fun setStyle(scale: Float, textOpacity: Float, bgOpacity: Float): Boolean {
        this.textOpacity = textOpacity
        this.bgOpacity = bgOpacity
        val s = scale.coerceIn(0.3f, 3f)
        val changed = s != userScale
        userScale = s
        return changed
    }

    // ---- measure / draw -----------------------------------------------------------------

    fun measure(maxWidthPx: Int) {
        barShader = buildBarShader() // accent colour may have changed with the theme
        u = baseU * userScale
        applyUnits()
        layoutCards(maxWidthPx)
        if (maxWidthPx > 0 && width > maxWidthPx) {
            // Never wider than the screen: shrink everything uniformly and lay out again.
            u *= maxWidthPx.toFloat() / width
            applyUnits()
            layoutCards(maxWidthPx)
        }
    }

    private fun applyUnits() {
        pTitle.textSize = 14f * u
        pTitle.letterSpacing = 0.06f
        pSub.textSize = 9.5f * u
        pLabel.textSize = 7.8f * u
        pValue.textSize = 12.5f * u
        pBig.textSize = 15f * u
        pHuge.textSize = 24f * u
        pGauge.textSize = 17f * u
    }

    private fun layoutCards(maxWidthPx: Int) {
        val m = model
        placeCount = 0
        val cardW = CARD_W * u
        val gap = GAP * u
        val pad = PAD * u

        val count = m.cardCount
        if (count == 0) {
            width = ceil(48f * u).toInt().coerceAtLeast(1)
            height = ceil(24f * u).toInt().coerceAtLeast(1)
            return
        }

        var cols = columnsSetting
        if (cols == 0) {
            val fit = floor((maxWidthPx - pad * 2f + gap) / (cardW + gap)).toInt()
            cols = fit.coerceIn(1, AUTO_MAX_COLUMNS)
        }
        cols = min(cols, min(count, 4)).coerceAtLeast(1)
        for (i in 0 until cols) colY[i] = pad

        fun place(type: Int, h: Float) {
            if (placeCount >= MAX_CARDS) return
            var best = 0
            for (i in 1 until cols) if (colY[i] < colY[best] - 0.01f) best = i
            placeType[placeCount] = type
            placeX[placeCount] = pad + best * (cardW + gap)
            placeY[placeCount] = colY[best]
            placeH[placeCount] = h
            placeCount++
            colY[best] += h + gap
        }

        if (m.cpu != null) place(T_CPU, GAUGE_H * u)
        if (m.gpu != null) place(T_GPU, GAUGE_H * u)
        if (m.net != null) place(T_NET, (if (showGraph) 124f else 94f) * u)
        if (m.storage != null) place(T_STORAGE, (if (m.storage.read != null) 98f else 66f) * u)
        if (m.sound != null) place(T_SOUND, 88f * u)
        if (m.thermal != null) place(T_THERMAL, (34f + max(1, m.thermal.bars.size) * 26f) * u)
        if (m.ram != null) place(T_RAM, GAUGE_H * u)

        var bottom = 0f
        for (i in 0 until cols) bottom = max(bottom, colY[i])
        width = ceil(pad * 2f + cols * cardW + (cols - 1) * gap).toInt().coerceAtLeast(1)
        height = ceil(bottom - gap + pad).toInt().coerceAtLeast(1)
    }

    fun draw(c: Canvas) {
        val m = model
        val w = CARD_W * u
        for (i in 0 until placeCount) {
            c.save()
            c.translate(placeX[i], placeY[i])
            cardBackground(c, w, placeH[i])
            when (placeType[i]) {
                T_CPU -> m.cpu?.let { gaugeCard(c, w, it, false) }
                T_GPU -> m.gpu?.let { gaugeCard(c, w, it, true) }
                T_NET -> m.net?.let { netCard(c, w, it) }
                T_STORAGE -> m.storage?.let { storageCard(c, w, it) }
                T_SOUND -> m.sound?.let { soundCard(c, w, it) }
                T_THERMAL -> m.thermal?.let { thermalCard(c, w, it) }
                T_RAM -> m.ram?.let { ramCard(c, w, it) }
            }
            c.restore()
        }
    }

    // ---- palette --------------------------------------------------------------------------

    private fun accent1(): Int = when (theme) {
        DashTheme.NEON -> 0xFF19C8FF.toInt()
        DashTheme.GREEN -> 0xFF1DF58C.toInt()
        DashTheme.MONO -> 0xFFE6E8EB.toInt()
    }

    private fun accent2(): Int = when (theme) {
        DashTheme.NEON -> 0xFFD02BD1.toInt()
        DashTheme.GREEN -> 0xFF19C8FF.toInt()
        DashTheme.MONO -> 0xFF9AA3AD.toInt()
    }

    private fun fg(): Int = 0xFFFFFFFF.toInt()
    private fun fg2(): Int = 0xFF8FA1B8.toInt()
    private fun track(): Int = 0xFF1B2636.toInt()

    private fun a(color: Int): Int {
        if (textOpacity >= 0.999f) return color
        val alpha = ((color ushr 24) * textOpacity).roundToInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (alpha shl 24)
    }

    private fun opacityAlpha(): Int = (textOpacity * 255f).roundToInt().coerceIn(0, 255)

    // ---- primitives -----------------------------------------------------------------------

    private fun text(
        c: Canvas, s: String, x: Float, y: Float, p: Paint, color: Int,
        align: Paint.Align = Paint.Align.LEFT,
    ) {
        p.color = a(color)
        p.textAlign = align
        c.drawText(s, x, y, p)
    }

    private fun cardBackground(c: Canvas, w: Float, h: Float) {
        val r = 7f * u
        val alpha = (bgOpacity * 255f).roundToInt().coerceIn(0, 255)
        if (alpha > 0) {
            pFill.shader = null
            pFill.color = 0x0B121C or (alpha shl 24)
            rect.set(0f, 0f, w, h)
            c.drawRoundRect(rect, r, r, pFill)
        }
        if (bgOpacity > 0.02f) {
            pStroke.shader = null
            pStroke.strokeWidth = max(1f, 1.1f * u)
            pStroke.color = 0x2C3C55 or ((alpha * 0.95f).roundToInt().coerceIn(0, 255) shl 24)
            val half = pStroke.strokeWidth / 2f
            rect.set(half, half, w - half, h - half)
            c.drawRoundRect(rect, r, r, pStroke)
        }
    }

    private fun header(c: Canvas, w: Float, type: Int, title: String, sub: String?) {
        icon(c, type, 10f * u, 7f * u)
        text(c, title, 30f * u, 20f * u, pTitle, fg())
        if (sub != null) text(c, sub, w - 10f * u, 19f * u, pSub, accent1(), Paint.Align.RIGHT)
    }

    /** 14 x 14 unit line icon. */
    private fun icon(c: Canvas, type: Int, x: Float, y: Float) {
        val k = u
        pStroke.shader = null
        pStroke.strokeWidth = max(1f, 1.15f * k)
        pStroke.color = a(fg())
        pFill.shader = null
        pFill.color = a(fg())
        when (type) {
            T_CPU -> {
                rect.set(x + 3.5f * k, y + 3.5f * k, x + 10.5f * k, y + 10.5f * k)
                c.drawRoundRect(rect, k, k, pStroke)
                rect.set(x + 5.7f * k, y + 5.7f * k, x + 8.3f * k, y + 8.3f * k)
                c.drawRect(rect, pFill)
                for (i in 0..2) {
                    val p = x + 4.8f * k + i * 2.2f * k
                    c.drawLine(p, y + 0.8f * k, p, y + 3.5f * k, pStroke)
                    c.drawLine(p, y + 10.5f * k, p, y + 13.2f * k, pStroke)
                    val q = y + 4.8f * k + i * 2.2f * k
                    c.drawLine(x + 0.8f * k, q, x + 3.5f * k, q, pStroke)
                    c.drawLine(x + 10.5f * k, q, x + 13.2f * k, q, pStroke)
                }
            }
            T_GPU -> {
                rect.set(x + 0.8f * k, y + 3f * k, x + 13.2f * k, y + 11f * k)
                c.drawRoundRect(rect, 1.2f * k, 1.2f * k, pStroke)
                c.drawCircle(x + 7f * k, y + 7f * k, 2.4f * k, pStroke)
                c.drawLine(x + 2.5f * k, y + 11f * k, x + 2.5f * k, y + 13f * k, pStroke)
            }
            T_NET -> {
                rect.set(x + 1f * k, y + 1.5f * k, x + 13f * k, y + 9.5f * k)
                c.drawRoundRect(rect, 1.2f * k, 1.2f * k, pStroke)
                c.drawLine(x + 7f * k, y + 9.5f * k, x + 7f * k, y + 12.5f * k, pStroke)
                c.drawLine(x + 4f * k, y + 12.5f * k, x + 10f * k, y + 12.5f * k, pStroke)
            }
            T_STORAGE -> {
                rect.set(x + 0.8f * k, y + 2.5f * k, x + 13.2f * k, y + 11.5f * k)
                c.drawRoundRect(rect, 1.4f * k, 1.4f * k, pStroke)
                rect.set(x + 3f * k, y + 7f * k, x + 7f * k, y + 9.2f * k)
                c.drawRect(rect, pFill)
                c.drawCircle(x + 10.6f * k, y + 8.1f * k, 0.8f * k, pFill)
            }
            T_SOUND -> {
                path.reset()
                path.moveTo(x + 1.5f * k, y + 5.2f * k)
                path.lineTo(x + 4.6f * k, y + 5.2f * k)
                path.lineTo(x + 8f * k, y + 2f * k)
                path.lineTo(x + 8f * k, y + 12f * k)
                path.lineTo(x + 4.6f * k, y + 8.8f * k)
                path.lineTo(x + 1.5f * k, y + 8.8f * k)
                path.close()
                c.drawPath(path, pFill)
                rect.set(x + 5.5f * k, y + 4.2f * k, x + 10.5f * k, y + 9.8f * k)
                c.drawArc(rect, -55f, 110f, false, pStroke)
                rect.set(x + 4.5f * k, y + 2.2f * k, x + 13f * k, y + 11.8f * k)
                c.drawArc(rect, -55f, 110f, false, pStroke)
            }
            T_THERMAL -> {
                pStroke.strokeWidth = max(1f, 1.9f * k)
                c.drawLine(x + 7f * k, y + 2f * k, x + 7f * k, y + 9f * k, pStroke)
                c.drawCircle(x + 7f * k, y + 10.6f * k, 2.5f * k, pFill)
            }
            T_RAM -> {
                rect.set(x + 0.8f * k, y + 3.5f * k, x + 13.2f * k, y + 10f * k)
                c.drawRoundRect(rect, 1f * k, 1f * k, pStroke)
                for (i in 0..3) {
                    val p = x + 3.4f * k + i * 2.4f * k
                    c.drawLine(p, y + 5.6f * k, p, y + 7.9f * k, pStroke)
                    c.drawLine(p, y + 10f * k, p, y + 12f * k, pStroke)
                }
            }
        }
    }

    /** Label bent along the top of a gauge, like the reference ("UTILIZATION" over the arc). */
    private fun curvedLabel(c: Canvas, cx: Float, cy: Float, r: Float, label: String) {
        val rr = r + 3.2f * u
        val sweep = 150f
        rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
        labelPath.reset()
        labelPath.addArc(rect, 270f - sweep / 2f, sweep)
        val len = rr * (sweep * 0.017453292f)
        val tw = pLabel.measureText(label)
        pLabel.color = a(fg2())
        pLabel.textAlign = Paint.Align.LEFT
        c.drawTextOnPath(label, labelPath, max(0f, (len - tw) / 2f), 0f, pLabel)
    }

    /** 270-degree gauge, open at the bottom. [r] is the outer radius. */
    private fun gauge(
        c: Canvas, cx: Float, cy: Float, r: Float, frac: Float, color: Int, tempStyle: Boolean,
        value: String, unit: String, label: String,
    ) {
        val stroke = 4.6f * u
        val rr = r - stroke / 2f
        rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
        pStroke.shader = null
        pStroke.strokeWidth = stroke
        pStroke.color = a(track())
        c.drawArc(rect, 135f, 270f, false, pStroke)
        val f = frac.coerceIn(0f, 1f)
        if (f > 0.004f) {
            if (tempStyle) {
                shaderMatrix.reset()
                shaderMatrix.postRotate(135f)
                shaderMatrix.postTranslate(cx, cy)
                tempShader.setLocalMatrix(shaderMatrix)
                pStroke.shader = tempShader
                pStroke.alpha = opacityAlpha()
            } else {
                pStroke.color = a(color)
            }
            c.drawArc(rect, 135f, 270f * f, false, pStroke)
            pStroke.shader = null
        }
        text(c, value, cx, cy + 5.2f * u, pGauge, fg(), Paint.Align.CENTER)
        if (unit.isNotEmpty()) text(c, unit, cx, cy + r * 0.82f, pLabel, fg2(), Paint.Align.CENTER)
        curvedLabel(c, cx, cy, r, label)
    }

    /** Bar whose fill carries the full gradient, scaled to the filled length. */
    private fun gradientBar(c: Canvas, x: Float, y: Float, w: Float, h: Float, frac: Float) {
        pFill.shader = null
        pFill.color = a(track())
        rect.set(x, y, x + w, y + h)
        c.drawRoundRect(rect, h / 2f, h / 2f, pFill)
        val f = frac.coerceIn(0f, 1f)
        if (f > 0.01f) {
            val fw = max(h, w * f)
            shaderMatrix.reset()
            shaderMatrix.postScale(fw, 1f)
            shaderMatrix.postTranslate(x, 0f)
            barShader.setLocalMatrix(shaderMatrix)
            pFill.shader = barShader
            pFill.alpha = opacityAlpha()
            rect.set(x, y, x + fw, y + h)
            c.drawRoundRect(rect, h / 2f, h / 2f, pFill)
            pFill.shader = null
        }
    }

    private fun solidBar(c: Canvas, x: Float, y: Float, w: Float, h: Float, frac: Float, color: Int) {
        pFill.shader = null
        pFill.color = a(track())
        rect.set(x, y, x + w, y + h)
        c.drawRoundRect(rect, h / 2f, h / 2f, pFill)
        val f = frac.coerceIn(0f, 1f)
        if (f > 0.01f) {
            pFill.color = a(color)
            rect.set(x, y, x + max(h, w * f), y + h)
            c.drawRoundRect(rect, h / 2f, h / 2f, pFill)
        }
    }

    private fun spark(c: Canvas, x: Float, y: Float, w: Float, h: Float, hist: History, color: Int) {
        val n = hist.size
        if (n < 2) return
        var maxV = MIN_NET_SCALE
        for (i in 0 until n) maxV = max(maxV, hist.get(i))
        maxV *= 1.15f
        val step = w / (HIST_SIZE - 1)
        val startX = x + w - step * (n - 1) // newest sample is always at the right edge
        path.reset()
        for (i in 0 until n) {
            val px = startX + step * i
            val py = y + h - (hist.get(i) / maxV).coerceIn(0f, 1f) * h
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        val lastX = startX + step * (n - 1)
        pStroke.shader = null
        pStroke.strokeWidth = max(1f, 1.3f * u)
        pStroke.color = a(color)
        c.drawPath(path, pStroke)
        path.lineTo(lastX, y + h)
        path.lineTo(startX, y + h)
        path.close()
        pFill.shader = null
        pFill.color = a((color and 0x00FFFFFF) or 0x30000000)
        c.drawPath(path, pFill)
    }

    // ---- cards ----------------------------------------------------------------------------

    /** Small muted label above a bold value, the stat block used throughout the reference. */
    private fun stat(c: Canvas, x: Float, y: Float, label: String, value: String, big: Boolean, unit: String = "") {
        text(c, label.uppercase(), x, y, pLabel, fg2())
        val p = if (big) pBig else pValue
        text(c, value, x, y + (if (big) 14f else 12.5f) * u, p, fg())
        if (unit.isNotEmpty()) {
            val vw = p.measureText(value)
            text(c, unit, x + vw + 2.5f * u, y + (if (big) 14f else 12.5f) * u, pLabel, fg2())
        }
    }

    private fun tempColor(t: Int?): Int = when {
        t == null -> fg2()
        t < 55 -> 0xFF2BE38A.toInt()
        t < 70 -> 0xFFE6E32B.toInt()
        t < 85 -> 0xFFFF9F1C.toInt()
        else -> 0xFFFF3B56.toInt()
    }

    private fun gaugeCard(c: Canvas, w: Float, g: DashGaugeCard, isGpu: Boolean) {
        header(c, w, if (isGpu) T_GPU else T_CPU, g.title, g.subtitle)
        val r = 24f * u
        val cy = (HEADER_H + LABEL_ROOM) * u + r
        val cx1 = 10f * u + r
        val cx2 = cx1 + 2f * r + 8f * u
        val util = g.utilPct
        val temp = g.tempC
        gauge(c, cx1, cy, r, (util ?: 0) / 100f, accent1(), false, util?.toString() ?: "--", "%", "UTILIZATION")
        gauge(c, cx2, cy, r, (temp ?: 0) / 100f, tempColor(temp), true, temp?.toString() ?: "--", "\u00B0C", "TEMPERATURE")

        // Stat column: hero figure first (clock for CPU, FPS for GPU), then up to two detail rows.
        val sx = cx2 + r + 16f * u
        text(c, g.heroLabel, sx, 38f * u, pLabel, fg2())
        val hv = if (isGpu && g.heroLabel == "FPS") accent1() else fg()
        text(c, g.heroValue, sx, 52f * u, pBig, hv)
        val tail = g.heroSub ?: g.heroUnit.takeIf { it.isNotEmpty() }
        if (tail != null) {
            text(c, tail, sx + pBig.measureText(g.heroValue) + 3f * u, 52f * u, pLabel, fg2())
        }
        val rows = g.rows
        if (rows.isNotEmpty()) stat(c, sx, 64f * u, rows[0].label, rows[0].value, false)
        if (rows.size > 1) stat(c, sx, 88f * u, rows[1].label, rows[1].value, false)
    }

    private fun netCard(c: Canvas, w: Float, n: DashNetCard) {
        header(c, w, T_NET, "NETWORK", null)
        val pad = 10f * u
        val rowH = (if (showGraph) 44f else 30f) * u
        val graphX = pad + 88f * u
        val graphW = w - pad - graphX
        for (k in 0..1) {
            val top = HEADER_H * u + 4f * u + k * rowH
            val label = if (k == 0) "Download" else "Upload"
            val value = if (k == 0) n.down else n.up
            val color = if (k == 0) accent1() else accent2()
            text(c, label, pad, top + 9f * u, pLabel, fg2())
            text(c, value, pad, top + 24f * u, pValue, fg())
            if (showGraph) spark(c, graphX, top + 2f * u, graphW, rowH - 8f * u, if (k == 0) netDown else netUp, color)
        }
    }

    private fun storageCard(c: Canvas, w: Float, s: DashStorageCard) {
        header(c, w, T_STORAGE, "STORAGE", s.subtitle)
        val pad = 10f * u
        solidBar(c, pad, 34f * u, w - pad * 2f, 7f * u, s.frac, accent1())
        text(c, s.usage, pad, 58f * u, pValue, fg())
        val rd = s.read
        val wr = s.write
        if (rd != null && wr != null) {
            stat(c, pad, 70f * u, "Read", rd, false)
            stat(c, w / 2f + 4f * u, 70f * u, "Write", wr, false)
        }
    }

    private fun soundCard(c: Canvas, w: Float, s: DashSoundCard) {
        header(c, w, T_SOUND, "SOUND", s.route)
        val pad = 10f * u
        val vol = s.volumePct
        text(c, if (vol != null) "$vol%" else "--", w - pad, 54f * u, pHuge, fg(), Paint.Align.RIGHT)
        val segs = SEGMENTS
        val gapS = 2.2f * u
        val segW = (w - pad * 2f - gapS * (segs - 1)) / segs
        val lit = if (vol == null) 0 else ((vol / 100f) * segs).roundToInt().coerceIn(0, segs)
        val top = 64f * u
        val h = 15f * u
        pFill.shader = null
        for (i in 0 until segs) {
            val x = pad + i * (segW + gapS)
            pFill.color = a(if (i < lit) segColor(i, segs) else track())
            rect.set(x, top, x + segW, top + h)
            c.drawRoundRect(rect, 1.5f * u, 1.5f * u, pFill)
        }
    }

    private fun segColor(i: Int, n: Int): Int {
        val t = i / (n - 1).coerceAtLeast(1).toFloat()
        val from = accent1()
        val mid = 0xFF2BE38A.toInt()
        val to = 0xFFC6E32B.toInt()
        return if (t < 0.5f) lerp(from, mid, t * 2f) else lerp(mid, to, (t - 0.5f) * 2f)
    }

    private fun lerp(c1: Int, c2: Int, t: Float): Int {
        fun ch(shift: Int): Int {
            val x = (c1 ushr shift) and 0xFF
            val y = (c2 ushr shift) and 0xFF
            return (x + (y - x) * t).roundToInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun thermalCard(c: Canvas, w: Float, t: DashThermalCard) {
        header(c, w, T_THERMAL, "THERMAL", null)
        val pad = 10f * u
        if (t.bars.isEmpty()) {
            text(c, "No sensors", pad, 46f * u, pLabel, fg2())
            return
        }
        for (i in t.bars.indices) {
            val b = t.bars[i]
            val top = 32f * u + i * 26f * u
            text(c, b.label.uppercase(), pad, top + 8f * u, pLabel, fg2())
            text(c, b.value, w - pad, top + 9f * u, pValue, fg(), Paint.Align.RIGHT)
            gradientBar(c, pad, top + 13f * u, w - pad * 2f, 6.5f * u, b.frac)
        }
    }

    private fun ramCard(c: Canvas, w: Float, r: DashRamCard) {
        header(c, w, T_RAM, "RAM", r.subtitle)
        val rad = 26f * u
        val cy = (HEADER_H + LABEL_ROOM) * u + rad
        val cx = 10f * u + rad
        val util = r.utilPct
        gauge(c, cx, cy, rad, (util ?: 0) / 100f, accent1(), false, util?.toString() ?: "--", "%", "UTILIZATION")
        val x = cx + rad + 22f * u
        stat(c, x, 46f * u, "Used", r.used, true)
        stat(c, x, 78f * u, "Total", r.total, true)
    }

    // ---- fixed-size ring buffer -----------------------------------------------------------

    private class History(private val cap: Int) {
        private val data = FloatArray(cap)
        private var head = 0
        var size = 0
            private set

        fun push(v: Float) {
            data[head] = v
            head = (head + 1) % cap
            if (size < cap) size++
        }

        /** 0 = oldest sample. */
        fun get(i: Int): Float = data[(head - size + i + cap * 2) % cap]
    }

    private companion object {
        const val HIST_SIZE = 40
        const val MAX_CARDS = 8
        const val AUTO_MAX_COLUMNS = 3
        const val SEGMENTS = 14
        const val MIN_NET_SCALE = 64f * 1024f

        const val CARD_W = 200f
        const val GAP = 6f
        const val PAD = 3f
        const val HEADER_H = 28f
        const val LABEL_ROOM = 11f
        const val GAUGE_H = 106f

        const val T_CPU = 0
        const val T_GPU = 1
        const val T_NET = 2
        const val T_STORAGE = 3
        const val T_SOUND = 4
        const val T_THERMAL = 5
        const val T_RAM = 6
    }
}
