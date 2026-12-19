package com.droidperf.overlay

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.droidperf.settings.DashTheme
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws the DASHBOARD overlay: independent rounded cards (CPU, GPU, Network, Storage, Sound,
 * Thermal, RAM) packed into 1..4 columns.
 *
 * Why it is light:
 *  - every Paint / Path / RectF is allocated once; [draw] allocates nothing;
 *  - all strings arrive pre-formatted in the [DashboardModel], so drawing is pure canvas calls;
 *  - the card layout is computed in [measure] only (when the card set / columns / scale change),
 *    never per frame;
 *  - [update] reports whether anything visible changed, so identical samples cost no redraw;
 *  - history buffers are fixed-size rings and are only fed while a graph is visible;
 *  - colours come from small lookup functions, no shaders / bitmaps / blur are used.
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

    private val baseU = density * 0.62f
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
    private val pSub = textPaint(tfMedium)
    private val pLabel = textPaint(tfMedium)
    private val pValue = textPaint(tfBold)
    private val pBig = textPaint(tfBold)
    private val pGauge = textPaint(tfBold)
    private val textPaints = arrayOf(pTitle, pSub, pLabel, pValue, pBig, pGauge)

    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val path = Path()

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
        pTitle.textSize = 10.5f * u
        pTitle.letterSpacing = 0.05f
        pSub.textSize = 8.4f * u
        pLabel.textSize = 8f * u
        pValue.textSize = 10f * u
        pBig.textSize = 18f * u
        pGauge.textSize = 14f * u
        for (p in textPaints) p.clearShadowLayer()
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

        if (m.cpu != null) place(T_CPU, gaugeCardH(m.cpu.rows.size))
        if (m.gpu != null) place(T_GPU, gaugeCardH(m.gpu.rows.size))
        if (m.net != null) place(T_NET, netCardH())
        if (m.storage != null) place(T_STORAGE, storageCardH(m.storage.read != null))
        if (m.sound != null) place(T_SOUND, SOUND_H * u)
        if (m.thermal != null) place(T_THERMAL, thermalCardH(m.thermal.bars.size))
        if (m.ram != null) place(T_RAM, RAM_H * u)

        var bottom = 0f
        for (i in 0 until cols) bottom = max(bottom, colY[i])
        width = ceil(pad * 2f + cols * cardW + (cols - 1) * gap).toInt().coerceAtLeast(1)
        height = ceil(bottom - gap + pad).toInt().coerceAtLeast(1)
    }

    fun draw(c: Canvas) {
        val m = model
        for (i in 0 until placeCount) {
            c.save()
            c.translate(placeX[i], placeY[i])
            val w = CARD_W * u
            val h = placeH[i]
            cardBackground(c, w, h)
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
    private fun fg2(): Int = 0xFF93A4BA.toInt()
    private fun track(): Int = 0xFF1E2A3A.toInt()

    private fun tempColor(t: Int?): Int = when {
        t == null -> fg2()
        t < 55 -> 0xFF2BE38A.toInt()
        t < 70 -> 0xFFC6E32B.toInt()
        t < 80 -> 0xFFFFB020.toInt()
        t < 90 -> 0xFFFF7A1F.toInt()
        else -> 0xFFFF3B56.toInt()
    }

    private fun a(color: Int): Int {
        if (textOpacity >= 0.999f) return color
        val alpha = ((color ushr 24) * textOpacity).roundToInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (alpha shl 24)
    }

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
        val r = 8f * u
        val alpha = (bgOpacity * 255f).roundToInt().coerceIn(0, 255)
        if (alpha > 0) {
            pFill.color = 0x0D1520 or (alpha shl 24)
            rect.set(0f, 0f, w, h)
            c.drawRoundRect(rect, r, r, pFill)
        }
        if (bgOpacity > 0.02f) {
            pStroke.strokeWidth = max(1f, 0.9f * u)
            pStroke.color = (0x2A3A52 or ((alpha * 0.9f).roundToInt().coerceIn(0, 255) shl 24))
            val half = pStroke.strokeWidth / 2f
            rect.set(half, half, w - half, h - half)
            c.drawRoundRect(rect, r, r, pStroke)
        }
    }

    private fun header(c: Canvas, w: Float, title: String, sub: String?) {
        val pad = 10f * u
        pFill.color = a(accent1())
        rect.set(pad, 8f * u, pad + 2.6f * u, 19f * u)
        c.drawRoundRect(rect, 1.3f * u, 1.3f * u, pFill)
        text(c, title, pad + 7f * u, 17f * u, pTitle, fg())
        if (sub != null) text(c, sub, w - pad, 17f * u, pSub, accent1(), Paint.Align.RIGHT)
    }

    /** 270-degree gauge, open at the bottom. [r] is the outer radius. */
    private fun gauge(
        c: Canvas, cx: Float, cy: Float, r: Float, frac: Float, color: Int,
        value: String, unit: String, label: String,
    ) {
        val stroke = 4.4f * u
        val rr = r - stroke / 2f
        rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
        pStroke.strokeWidth = stroke
        pStroke.color = a(track())
        c.drawArc(rect, 135f, 270f, false, pStroke)
        val f = frac.coerceIn(0f, 1f)
        if (f > 0.004f) {
            pStroke.color = a(color)
            c.drawArc(rect, 135f, 270f * f, false, pStroke)
        }
        text(c, value, cx, cy + 4.6f * u, pGauge, fg(), Paint.Align.CENTER)
        if (unit.isNotEmpty()) text(c, unit, cx, cy + r * 0.82f, pLabel, fg2(), Paint.Align.CENTER)
        text(c, label, cx, cy + r + 9.5f * u, pLabel, fg2(), Paint.Align.CENTER)
    }

    private fun hBar(c: Canvas, x: Float, y: Float, w: Float, h: Float, frac: Float, color: Int) {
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
        pStroke.strokeWidth = max(1f, 1.1f * u)
        pStroke.color = a(color)
        c.drawPath(path, pStroke)
        path.lineTo(lastX, y + h)
        path.lineTo(startX, y + h)
        path.close()
        pFill.color = a((color and 0x00FFFFFF) or 0x33000000)
        c.drawPath(path, pFill)
    }

    // ---- card heights (units -> px) -------------------------------------------------------

    /** Header 24 + gauges (cy 49, r 21) + labels => rows start at 84. */
    private fun gaugeCardH(rows: Int): Float = (84f + rows * ROW_H + 6f) * u

    private fun netCardH(): Float = (if (showGraph) 24f + 2f * 34f + 6f else 24f + 2f * 24f + 6f) * u

    private fun storageCardH(io: Boolean): Float = (24f + 28f + (if (io) 26f else 0f) + 6f) * u

    private fun thermalCardH(bars: Int): Float = (24f + max(1, bars) * 22f + 4f) * u

    // ---- cards ----------------------------------------------------------------------------

    private fun gaugeCard(c: Canvas, w: Float, g: DashGaugeCard, isGpu: Boolean) {
        header(c, w, g.title, g.subtitle)
        val r = 21f * u
        val cy = (GAUGE_TOP + 4f) * u + r
        val cx1 = 10f * u + r
        val cx2 = cx1 + 2f * r + 6f * u
        val util = g.utilPct
        val temp = g.tempC
        gauge(c, cx1, cy, r, (util ?: 0) / 100f, accent1(), util?.toString() ?: "--", "%", "UTIL")
        gauge(c, cx2, cy, r, (temp ?: 0) / 100f, tempColor(temp), temp?.toString() ?: "--", "\u00B0C", "TEMP")

        // Hero figure (clock for CPU, FPS for GPU) on the right of the gauges.
        val hx = cx2 + r + 9f * u
        text(c, g.heroLabel, hx, cy - 10f * u, pLabel, fg2())
        text(c, g.heroValue, hx, cy + 8f * u, pBig, if (isGpu && g.heroLabel == "FPS") accent1() else fg())
        val sub = g.heroSub ?: g.heroUnit.takeIf { it.isNotEmpty() }
        if (sub != null) text(c, sub, hx, cy + 19f * u, pLabel, fg2())

        // Rows start below the gauge labels.
        var y = cy + r + 14f * u
        for (row in g.rows) {
            y += ROW_H * u
            text(c, row.label, 10f * u, y - 2.4f * u, pLabel, fg2())
            text(c, row.value, w - 10f * u, y - 2.4f * u, pValue, fg(), Paint.Align.RIGHT)
        }
    }

    private fun netCard(c: Canvas, w: Float, n: DashNetCard) {
        header(c, w, "NETWORK", null)
        val pad = 10f * u
        val rowH = (if (showGraph) 34f else 24f) * u
        val graphX = pad + 74f * u
        val graphW = w - pad - graphX
        for (k in 0..1) {
            val top = 24f * u + k * rowH
            val label = if (k == 0) "Download" else "Upload"
            val value = if (k == 0) n.down else n.up
            val color = if (k == 0) accent1() else accent2()
            text(c, label, pad, top + 9f * u, pLabel, fg2())
            text(c, value, pad, top + 21f * u, pValue, fg())
            if (showGraph) spark(c, graphX, top + 3f * u, graphW, rowH - 8f * u, if (k == 0) netDown else netUp, color)
        }
    }

    private fun storageCard(c: Canvas, w: Float, s: DashStorageCard) {
        header(c, w, "STORAGE", s.subtitle)
        val pad = 10f * u
        hBar(c, pad, 28f * u, w - pad * 2f, 6f * u, s.frac, accent1())
        text(c, s.usage, pad, 49f * u, pValue, fg())
        val rd = s.read
        val wr = s.write
        if (rd != null && wr != null) {
            text(c, "Read", pad, 63f * u, pLabel, fg2())
            text(c, rd, w - pad, 63f * u, pValue, fg(), Paint.Align.RIGHT)
            text(c, "Write", pad, 76f * u, pLabel, fg2())
            text(c, wr, w - pad, 76f * u, pValue, fg(), Paint.Align.RIGHT)
        }
    }

    private fun soundCard(c: Canvas, w: Float, s: DashSoundCard) {
        header(c, w, "SOUND", s.route)
        val pad = 10f * u
        val vol = s.volumePct
        text(c, if (vol != null) "$vol%" else "--", pad, 50f * u, pBig, fg())
        // Segmented volume bar; segment colour runs from accent through green to yellow.
        val segs = SEGMENTS
        val gapS = 2f * u
        val segW = (w - pad * 2f - gapS * (segs - 1)) / segs
        val lit = if (vol == null) 0 else ((vol / 100f) * segs).roundToInt().coerceIn(0, segs)
        val top = 58f * u
        val h = 12f * u
        for (i in 0 until segs) {
            val x = pad + i * (segW + gapS)
            pFill.color = a(if (i < lit) segColor(i, segs) else track())
            rect.set(x, top, x + segW, top + h)
            c.drawRoundRect(rect, 1.4f * u, 1.4f * u, pFill)
        }
    }

    private fun segColor(i: Int, n: Int): Int {
        val t = i / (n - 1).coerceAtLeast(1).toFloat()
        val from = accent1()
        val mid = 0xFF2BE38A.toInt()
        val to = 0xFFE6E32B.toInt()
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
        header(c, w, "THERMAL", null)
        val pad = 10f * u
        if (t.bars.isEmpty()) {
            text(c, "No sensors", pad, 40f * u, pLabel, fg2())
            return
        }
        for (i in t.bars.indices) {
            val b = t.bars[i]
            val top = 24f * u + i * 22f * u
            text(c, b.label, pad, top + 9f * u, pLabel, fg2())
            text(c, b.value, w - pad, top + 9f * u, pValue, fg(), Paint.Align.RIGHT)
            hBar(c, pad, top + 13f * u, w - pad * 2f, 4.6f * u, b.frac, tempColor(b.tempC))
        }
    }

    private fun ramCard(c: Canvas, w: Float, r: DashRamCard) {
        header(c, w, "RAM", r.subtitle)
        val rad = 22f * u
        val cy = 28f * u + rad
        val cx = 10f * u + rad
        val util = r.utilPct
        gauge(c, cx, cy, rad, (util ?: 0) / 100f, accent1(), util?.toString() ?: "--", "%", "UTIL")
        val x = cx + rad + 14f * u
        text(c, "USED", x, cy - 12f * u, pLabel, fg2())
        text(c, r.used, x, cy + 1f * u, pValue, fg())
        text(c, "TOTAL", x, cy + 14f * u, pLabel, fg2())
        text(c, r.total, x, cy + 27f * u, pValue, fg())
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
        const val SEGMENTS = 12
        const val MIN_NET_SCALE = 64f * 1024f

        const val CARD_W = 170f
        const val GAP = 6f
        const val PAD = 3f
        const val GAUGE_TOP = 24f
        const val ROW_H = 12f
        const val SOUND_H = 80f
        const val RAM_H = 84f

        const val T_CPU = 0
        const val T_GPU = 1
        const val T_NET = 2
        const val T_STORAGE = 3
        const val T_SOUND = 4
        const val T_THERMAL = 5
        const val T_RAM = 6
    }
}
