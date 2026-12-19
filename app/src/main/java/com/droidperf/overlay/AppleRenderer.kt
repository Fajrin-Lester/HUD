package com.droidperf.overlay

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.droidperf.settings.AppleLayout
import com.droidperf.settings.AppleTheme
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws the Apple-style overlay (rings, bars, sparklines) on a plain [Canvas].
 *
 * Performance notes: every Paint/Path/RectF is allocated once; the layout pass ([run]) is shared
 * by measuring (canvas == null) and drawing so both always agree; and a re-measure is only
 * requested by the caller when [update] reports that the content size changed.
 *
 * All dimensions are written in "design units" (1 unit = 1 dp at 100 % size) multiplied by [u].
 */
internal class AppleRenderer(private val density: Float) {

    private var model = AppleModel.EMPTY
    private var theme = AppleTheme.DARK
    private var layout = AppleLayout.BAR_RING
    private var cornerPct = 100
    private var showGraph = true
    private var textOpacity = 1f
    private var bgOpacity = 0.85f
    private var sig = Int.MIN_VALUE

    /** False when the last [update] left every drawn pixel identical, so the view can skip a frame. */
    var redrawNeeded = true
        private set

    /** 100 % of the size slider is a bit smaller than the other styles so a bar fits a phone. */
    private val baseU = density * 0.72f
    private var userScale = 1f
    private var u = baseU

    var width = 1
        private set
    var height = 1
        private set
    private var outW = 1f
    private var outH = 1f

    private val cpuHist = History(HIST_SIZE)
    private val gpuHist = History(HIST_SIZE)
    private val fpsHist = History(HIST_SIZE)

    private val tfBold = Typeface.create("sans-serif", Typeface.BOLD)
    private val tfMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private fun textPaint(tf: Typeface) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = tf
        fontFeatureSettings = "tnum" // tabular digits: numbers never jitter or change width
    }

    private val pTitle = textPaint(tfBold)
    private val pBig = textPaint(tfBold)
    private val pBigS = textPaint(tfBold)
    private val pFps = textPaint(tfBold)
    private val pLabel = textPaint(tfMedium)
    private val pValue = textPaint(tfMedium)
    private val pCenter = textPaint(tfBold)
    private val textPaints = arrayOf(pTitle, pBig, pBigS, pFps, pLabel, pValue, pCenter)

    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()
    private val path = Path()

    // ---- configuration ------------------------------------------------------------------

    /** @return true when the size of the overlay changed and the view must be re-measured. */
    fun update(
        m: AppleModel,
        theme: AppleTheme,
        layout: AppleLayout,
        cornerPct: Int,
        showGraph: Boolean,
        sample: Boolean,
    ): Boolean {
        if (sample) {
            cpuHist.push(m.cpu?.loadPct?.toFloat() ?: 0f)
            gpuHist.push(m.gpu?.loadPct?.toFloat() ?: 0f)
            fpsHist.push(m.fps?.fps?.toFloat() ?: 0f)
        }
        val visualChanged = m != this.model || theme != this.theme || layout != this.layout ||
            cornerPct.coerceIn(0, 100) != this.cornerPct || showGraph != this.showGraph ||
            (sample && showGraph)
        val newSig = ((m.signature() * 31 + theme.ordinal) * 31 + layout.ordinal) * 31 +
            (if (showGraph) 1 else 0)
        val changed = newSig != sig
        redrawNeeded = changed || visualChanged
        sig = newSig
        this.model = m
        this.theme = theme
        this.layout = layout
        this.cornerPct = cornerPct.coerceIn(0, 100)
        this.showGraph = showGraph
        return changed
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
        run(null)
        if (maxWidthPx > 0 && outW > maxWidthPx) {
            // Never let the overlay grow wider than the screen: shrink everything uniformly.
            u *= maxWidthPx / outW
            applyUnits()
            run(null)
        }
        width = ceil(outW).toInt().coerceAtLeast(1)
        height = ceil(outH).toInt().coerceAtLeast(1)
    }

    fun draw(c: Canvas) {
        drawPanel(c)
        run(c)
    }

    private fun applyUnits() {
        pTitle.textSize = 9f * u
        pTitle.letterSpacing = 0.04f
        pBig.textSize = 22f * u
        pBigS.textSize = 17f * u
        pFps.textSize = 28f * u
        pLabel.textSize = 8.6f * u
        pValue.textSize = 9.6f * u
        pCenter.textSize = 11f * u
        val shadow = theme == AppleTheme.CLEAR
        for (p in textPaints) {
            if (shadow) p.setShadowLayer(2f * u, 0f, 1f * u, 0x99000000.toInt()) else p.clearShadowLayer()
        }
    }

    private fun run(c: Canvas?) {
        if (c == null) {
            // Shadow state depends on the theme, which may have changed since the last measure.
            applyUnits()
        }
        val m = model
        if (m.cpu == null && m.gpu == null && m.fps == null && m.bat == null) {
            outW = 48f * u; outH = 24f * u
            return
        }
        when (layout) {
            AppleLayout.PILL -> runPill(c, m)
            AppleLayout.BAR_RING -> runBar(c, m, MODE_RING)
            AppleLayout.BAR_BARS -> runBar(c, m, MODE_BARS)
            AppleLayout.BAR_PERCENT -> runBar(c, m, MODE_PERCENT)
            AppleLayout.CARD -> runCard(c, m)
        }
    }

    // ---- palette --------------------------------------------------------------------------

    private fun fg(): Int = when (theme) {
        AppleTheme.WHITE -> 0xFF1C1C1E.toInt()
        else -> 0xFFFFFFFF.toInt()
    }

    private fun fg2(): Int = when (theme) {
        AppleTheme.DARK -> 0xFF98989F.toInt()
        AppleTheme.WHITE -> 0xFF6C6C70.toInt()
        AppleTheme.CLEAR -> 0xFFD8D8DC.toInt()
    }

    private fun divider(): Int = when (theme) {
        AppleTheme.DARK -> 0xFF3A3A3C.toInt()
        AppleTheme.WHITE -> 0xFFB0B0B6.toInt()
        AppleTheme.CLEAR -> 0x59FFFFFF
    }

    private fun track(): Int = when (theme) {
        AppleTheme.DARK -> 0xFF3A3A3C.toInt()
        AppleTheme.WHITE -> 0xFFC4C4CA.toInt()
        AppleTheme.CLEAR -> 0x40FFFFFF
    }

    private fun a(color: Int): Int {
        if (textOpacity >= 0.999f) return color
        val alpha = ((color ushr 24) * textOpacity).roundToInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (alpha shl 24)
    }

    private fun tempColor(t: Int?): Int = when {
        t == null -> fg2()
        t >= 85 -> AppleFormatter.COLOR_HOT
        else -> AppleFormatter.COLOR_WARM
    }

    // ---- panel ----------------------------------------------------------------------------

    private fun drawPanel(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val radius = if (layout == AppleLayout.PILL) h / 2f
        else min(h / 2f, (6f + 16f * cornerPct / 100f) * u)
        rect.set(0f, 0f, w, h)

        val base = when (theme) {
            AppleTheme.DARK -> 0x161618
            AppleTheme.WHITE -> 0xE3E2E7
            AppleTheme.CLEAR -> 0x000000
        }
        val alpha = (bgOpacity * (if (theme == AppleTheme.CLEAR) 0.35f else 1f) * 255f)
            .roundToInt().coerceIn(0, 255)
        if (alpha > 0) {
            pFill.style = Paint.Style.FILL
            pFill.color = base or (alpha shl 24)
            c.drawRoundRect(rect, radius, radius, pFill)
        }
        if (bgOpacity > 0.02f) {
            pStroke.strokeWidth = max(1f, u)
            pStroke.color = when (theme) {
                AppleTheme.DARK -> 0x1FFFFFFF
                AppleTheme.WHITE -> 0x1A000000
                AppleTheme.CLEAR -> 0x33FFFFFF
            }
            val half = pStroke.strokeWidth / 2f
            rect.set(half, half, w - half, h - half)
            c.drawRoundRect(rect, radius, radius, pStroke)
        }
    }

    // ---- primitives -----------------------------------------------------------------------

    /** Draws [s] (or just measures it when [c] is null) and returns its width. */
    private fun text(
        c: Canvas?, s: String, x: Float, y: Float, p: Paint, color: Int,
        align: Paint.Align = Paint.Align.LEFT,
    ): Float {
        if (c != null) {
            p.color = a(color)
            p.textAlign = align
            c.drawText(s, x, y, p)
        }
        return p.measureText(s)
    }

    private fun ring(c: Canvas, cx: Float, cy: Float, r: Float, stroke: Float, frac: Float, color: Int) {
        pStroke.strokeWidth = stroke
        pStroke.color = a(track())
        c.drawCircle(cx, cy, r, pStroke)
        val f = frac.coerceIn(0f, 1f)
        if (f > 0.004f) {
            rect.set(cx - r, cy - r, cx + r, cy + r)
            pStroke.color = a(color)
            c.drawArc(rect, -90f, 360f * f, false, pStroke)
        }
    }

    private fun hBar(c: Canvas, x: Float, y: Float, w: Float, frac: Float, color: Int) {
        val h = max(1.5f, 2.2f * u)
        pFill.style = Paint.Style.FILL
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

    private fun vDivider(c: Canvas, x: Float, cy: Float, halfLen: Float) {
        pStroke.strokeWidth = max(1f, 0.8f * u)
        pStroke.color = a(divider())
        c.drawLine(x, cy - halfLen, x, cy + halfLen, pStroke)
    }

    private fun spark(c: Canvas, x: Float, y: Float, w: Float, h: Float, hist: History, color: Int, fixedMax: Float) {
        val n = hist.size
        if (n < 2) return
        var maxV = fixedMax
        if (maxV <= 0f) {
            maxV = 30f
            for (i in 0 until n) maxV = max(maxV, hist.get(i))
            maxV *= 1.15f
        }
        val step = w / (HIST_SIZE - 1)
        // Right-align so the newest sample is always at the right edge, like a live graph.
        val startX = x + w - step * (n - 1)
        path.reset()
        for (i in 0 until n) {
            val px = startX + step * i
            val py = y + h - (hist.get(i) / maxV).coerceIn(0f, 1f) * h
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        val lastX = startX + step * (n - 1)
        pStroke.strokeWidth = max(1f, 1.1f * u)
        pStroke.strokeJoin = Paint.Join.ROUND
        pStroke.color = a(color)
        c.drawPath(path, pStroke)
        path.lineTo(lastX, y + h)
        path.lineTo(startX, y + h)
        path.close()
        pFill.style = Paint.Style.FILL
        pFill.color = a((color and 0x00FFFFFF) or 0x40000000)
        c.drawPath(path, pFill)
    }

    private fun rowsWidth(rows: List<AppleRow>): Float {
        var lw = 0f
        var vw = 0f
        for (r in rows) {
            lw = max(lw, pLabel.measureText(r.label))
            vw = max(vw, pValue.measureText(r.value))
        }
        return lw + 9f * u + vw
    }

    /**
     * Label/value rows, vertically centred on [cy]. Values are right-aligned in a column of
     * [colW]; with [bars] each row gets a thin progress bar underneath.
     */
    private fun rows(c: Canvas?, x: Float, cy: Float, colW: Float, rows: List<AppleRow>, bars: Boolean, accent: Int) {
        if (c == null || rows.isEmpty()) return
        val rowH = if (bars) 15f * u else 12f * u
        val top0 = cy - rows.size * rowH / 2f
        for (i in rows.indices) {
            val r = rows[i]
            val top = top0 + i * rowH
            val base = top + 9.6f * u
            text(c, r.label, x, base, pLabel, fg2())
            text(c, r.value, x + colW, base, pValue, fg(), Paint.Align.RIGHT)
            if (bars && r.frac >= 0f) hBar(c, x, top + 11.6f * u, colW, r.frac, accent)
        }
    }

    // ---- bar layouts ----------------------------------------------------------------------

    private fun runBar(c: Canvas?, m: AppleModel, mode: Int) {
        val bars = mode == MODE_BARS
        val h = (if (bars) 68f else 60f) * u
        val cy = h / 2f
        val padX = 14f * u
        val halfGap = 12f * u
        var x = padX
        var first = true

        fun gap() {
            if (!first) {
                x += halfGap
                if (c != null) vDivider(c, x, cy, h * 0.28f)
                x += halfGap
            }
            first = false
        }

        m.cpu?.let { gap(); x += sectionBlock(c, x, cy, it, mode) }
        m.gpu?.let { gap(); x += sectionBlock(c, x, cy, it, mode) }
        m.fps?.let { gap(); x += fpsBlock(c, x, cy, h, it, bars) }
        m.bat?.let { gap(); x += batBlock(c, x, cy, it, bars) }

        outW = x + padX
        outH = h
    }

    private fun sectionBlock(c: Canvas?, x0: Float, cy: Float, s: AppleSection, mode: Int): Float {
        var x = x0
        val percent = mode == MODE_PERCENT
        val ringR = (if (percent) 18f else 17f) * u

        if (s.showLoad) {
            if (c != null) {
                val cx = x + ringR
                val stroke = 3.2f * u
                ring(c, cx, cy, ringR - stroke / 2f, stroke, (s.loadPct ?: 0) / 100f, s.accent)
                if (percent) {
                    // Inner ring: temperature on a 0..100 °C scale.
                    ring(c, cx, cy, ringR - stroke * 1.5f - 1.4f * u, stroke, (s.tempC ?: 0) / 100f, AppleFormatter.COLOR_WARM)
                } else {
                    text(c, s.loadPct?.toString() ?: "--", cx, cy + 4f * u, pCenter, fg(), Paint.Align.CENTER)
                }
            }
            x += ringR * 2f + 8f * u
        }

        val loadStr = s.loadPct?.toString() ?: "--"
        val tempStr = s.tempC?.toString() ?: "--"
        val big: String
        val sub: String?
        if (percent) {
            big = if (s.showLoad) "$loadStr%" else "$tempStr\u00B0"
            sub = if (s.showLoad && s.showTemp) "$tempStr\u00B0C" else null
        } else {
            big = if (s.showTemp) "$tempStr\u00B0" else "$loadStr%"
            sub = null
        }
        val titleBase = cy + (if (percent) -14f else -7f) * u
        val bigBase = cy + (if (percent) 7f else 14f) * u
        val colW = max(
            pTitle.measureText(s.title),
            max(pBig.measureText(big), sub?.let { pValue.measureText(it) } ?: 0f),
        )
        if (c != null) {
            text(c, s.title, x, titleBase, pTitle, s.accent)
            text(c, big, x, bigBase, pBig, fg())
            if (sub != null) text(c, sub, x, cy + 21f * u, pValue, tempColor(s.tempC))
        }
        x += colW

        if (s.rows.isNotEmpty()) {
            x += 10f * u
            val rw = rowsWidth(s.rows)
            rows(c, x, cy, rw, s.rows, mode == MODE_BARS, s.accent)
            x += rw
        }
        return x - x0
    }

    private fun fpsBlock(c: Canvas?, x0: Float, cy: Float, h: Float, f: AppleFps, bars: Boolean): Float {
        val graph = showGraph
        val shift = if (graph) -4f * u else 0f
        val fpsStr = f.fps?.toString() ?: "--"
        val list = ArrayList<AppleRow>(2)
        f.low?.let { list += AppleRow("1%", it.toString()) }
        f.frameMs?.let { list += AppleRow("FT", it) }

        val bigW = pFps.measureText(fpsStr)
        var w = max(bigW, pTitle.measureText("FPS"))
        val rw = if (list.isNotEmpty()) rowsWidth(list) else 0f
        if (list.isNotEmpty()) w = max(bigW, pTitle.measureText("FPS")) + 10f * u + rw

        if (c != null) {
            text(c, "FPS", x0, cy - 7f * u + shift, pTitle, AppleFormatter.COLOR_FPS)
            text(c, fpsStr, x0, cy + 16f * u + shift, pFps, fg())
            if (list.isNotEmpty()) {
                rows(c, x0 + max(bigW, pTitle.measureText("FPS")) + 10f * u, cy + shift, rw, list, false, AppleFormatter.COLOR_FPS)
            }
            if (graph) spark(c, x0, h - 15f * u, w, 9f * u, fpsHist, AppleFormatter.COLOR_FPS, 0f)
        }
        return w
    }

    private fun batBlock(c: Canvas?, x0: Float, cy: Float, b: AppleBat, bars: Boolean): Float {
        val label = "BAT"
        val dot = 5f * u
        val unitW = pValue.measureText(b.unit)
        val valW = pBig.measureText(b.value) + 2f * u + unitW
        val w = max(dot + 4f * u + pTitle.measureText(label), valW)
        if (c != null) {
            pFill.style = Paint.Style.FILL
            pFill.color = a(AppleFormatter.COLOR_FPS)
            c.drawCircle(x0 + dot / 2f, cy - 9.6f * u, dot / 2f, pFill)
            text(c, label, x0 + dot + 4f * u, cy - 7f * u, pTitle, AppleFormatter.COLOR_FPS)
            val vw = text(c, b.value, x0, cy + 14f * u, pBig, fg())
            text(c, b.unit, x0 + vw + 2f * u, cy + 14f * u, pValue, fg2())
            if (bars) hBar(c, x0, cy + 20f * u, w, b.frac, AppleFormatter.COLOR_FPS)
        }
        return w
    }

    // ---- pill layout ----------------------------------------------------------------------

    private fun runPill(c: Canvas?, m: AppleModel) {
        val h = 48f * u
        val cy = h / 2f
        val padX = 12f * u
        val halfGap = 11f * u
        var x = padX
        var first = true

        fun gap() {
            if (!first) {
                x += halfGap
                if (c != null) vDivider(c, x, cy, h * 0.28f)
                x += halfGap
            }
            first = false
        }

        m.cpu?.let { gap(); x += pillSection(c, x, cy, it, ringFirst = true) }
        m.fps?.let {
            gap()
            val fpsStr = it.fps?.toString() ?: "--"
            x += pillStat(c, x, cy, "FPS", fpsStr)
            val low = it.low
            if (low != null) {
                x += 14f * u
                x += pillStat(c, x, cy, "1% LOW", low.toString())
            }
        }
        m.gpu?.let { gap(); x += pillSection(c, x, cy, it, ringFirst = false) }

        outW = x + padX
        outH = h
    }

    private fun pillStat(c: Canvas?, x: Float, cy: Float, label: String, value: String): Float {
        if (c != null) {
            text(c, label, x, cy - 8f * u, pTitle, fg2())
            text(c, value, x, cy + 13f * u, pBig, fg())
        }
        return max(pTitle.measureText(label), pBig.measureText(value))
    }

    private fun pillSection(c: Canvas?, x0: Float, cy: Float, s: AppleSection, ringFirst: Boolean): Float {
        val r = 15f * u
        val loadStr = s.loadPct?.toString() ?: "--"
        val tempStr = s.tempC?.toString() ?: "--"
        val big = if (s.showTemp) "$tempStr\u00B0" else "$loadStr%"
        val sub = s.rows.firstOrNull()?.value
        val colW = max(
            pTitle.measureText(s.title),
            max(pBigS.measureText(big), sub?.let { pLabel.measureText(it) } ?: 0f),
        )
        val ringW = if (s.showLoad) r * 2f else 0f
        val spacing = if (s.showLoad) 7f * u else 0f
        var colX = x0
        var ringX = x0
        if (ringFirst) colX = x0 + ringW + spacing else ringX = x0 + colW + spacing

        if (c != null) {
            text(c, s.title, colX, cy - 9f * u, pTitle, s.accent)
            text(c, big, colX, cy + 7f * u, pBigS, fg())
            if (sub != null) text(c, sub, colX, cy + 19f * u, pLabel, fg2())
            if (s.showLoad) {
                val stroke = 3f * u
                val cx = ringX + r
                ring(c, cx, cy, r - stroke / 2f, stroke, (s.loadPct ?: 0) / 100f, s.accent)
                text(c, loadStr, cx, cy + 4f * u, pCenter, fg(), Paint.Align.CENTER)
            }
        }
        return colW + ringW + spacing
    }

    // ---- card layout ----------------------------------------------------------------------

    private fun runCard(c: Canvas?, m: AppleModel) {
        val w = 190f * u
        val pad = 14f * u
        val inner = w - pad * 2f
        var y = 12f * u

        fun separator() {
            if (c != null) {
                pStroke.strokeWidth = max(1f, 0.8f * u)
                pStroke.color = a(divider())
                c.drawLine(pad, y, w - pad, y, pStroke)
            }
            y += 9f * u
        }

        var first = true
        fun block(draw: () -> Unit) {
            if (!first) separator()
            first = false
            draw()
        }

        m.cpu?.let { s -> block { cardSection(c, s, pad, inner, y, cpuHist).also { y += it } } }
        m.gpu?.let { s -> block { cardSection(c, s, pad, inner, y, gpuHist).also { y += it } } }
        m.fps?.let { f -> block { cardFps(c, f, pad, inner, y).also { y += it } } }
        m.bat?.let { b ->
            block {
                if (c != null) {
                    pFill.style = Paint.Style.FILL
                    pFill.color = a(AppleFormatter.COLOR_FPS)
                    c.drawCircle(pad + 2.5f * u, y + 7f * u, 2.5f * u, pFill)
                    text(c, "BAT", pad + 9f * u, y + 10f * u, pTitle, AppleFormatter.COLOR_FPS)
                    text(c, b.unit, w - pad, y + 12f * u, pValue, fg2(), Paint.Align.RIGHT)
                    val unitW = pValue.measureText(b.unit)
                    text(c, b.value, w - pad - unitW - 2f * u, y + 13f * u, pBigS, fg(), Paint.Align.RIGHT)
                }
                y += 17f * u
            }
        }

        outW = w
        outH = y + 12f * u
    }

    private fun cardSection(c: Canvas?, s: AppleSection, x: Float, inner: Float, y: Float, hist: History): Float {
        val right = x + inner
        val loadStr = s.loadPct?.toString() ?: "--"
        val tempStr = s.tempC?.toString() ?: "--"
        if (c != null) {
            text(c, s.title, x, y + 8f * u, pTitle, s.accent)
            if (s.showLoad && s.showTemp) text(c, "load", right, y + 8f * u, pLabel, fg2(), Paint.Align.RIGHT)
            when {
                s.showTemp -> text(c, "$tempStr\u00B0", x, y + 32f * u, pBig, fg())
                else -> text(c, "$loadStr%", x, y + 32f * u, pBig, fg())
            }
            if (s.showLoad && s.showTemp) text(c, "$loadStr%", right, y + 32f * u, pBig, fg(), Paint.Align.RIGHT)
        }
        val top = y + 40f * u
        val graphH = 32f * u
        val rowH = 11.5f * u
        val graph = showGraph && s.showLoad
        var rowsX = x
        var rowsW = inner
        if (graph) {
            if (c != null) spark(c, x, top, 60f * u, graphH, hist, s.accent, 100f)
            rowsX = x + 72f * u
            rowsW = inner - 72f * u
        }
        val rowsH = s.rows.size * rowH
        if (c != null && s.rows.isNotEmpty()) {
            for (i in s.rows.indices) {
                val r = s.rows[i]
                val base = top + i * rowH + 9f * u
                text(c, r.label, rowsX, base, pLabel, fg2())
                text(c, r.value, rowsX + rowsW, base, pValue, fg(), Paint.Align.RIGHT)
            }
        }
        val area = max(if (graph) graphH else 0f, rowsH)
        return 40f * u + area + 4f * u
    }

    private fun cardFps(c: Canvas?, f: AppleFps, x: Float, inner: Float, y: Float): Float {
        val right = x + inner
        val fpsStr = f.fps?.toString() ?: "--"
        val list = ArrayList<AppleRow>(2)
        f.low?.let { list += AppleRow("1%", it.toString()) }
        f.frameMs?.let { list += AppleRow("FT", it) }
        val rowH = 11.5f * u
        if (c != null) {
            text(c, "FPS", x, y + 8f * u, pTitle, AppleFormatter.COLOR_FPS)
            text(c, fpsStr, x, y + 36f * u, pFps, fg())
            for (i in list.indices) {
                val r = list[i]
                val base = y + 14f * u + i * rowH + 9f * u
                text(c, r.label, x + 84f * u, base, pLabel, fg2())
                text(c, r.value, right, base, pValue, fg(), Paint.Align.RIGHT)
            }
            if (showGraph) spark(c, x, y + 44f * u, inner, 10f * u, fpsHist, AppleFormatter.COLOR_FPS, 0f)
        }
        return 44f * u + (if (showGraph) 10f * u else 0f) + 4f * u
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
        const val HIST_SIZE = 48
        const val MODE_RING = 0
        const val MODE_BARS = 1
        const val MODE_PERCENT = 2
    }
}
