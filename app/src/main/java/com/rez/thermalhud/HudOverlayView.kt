package com.rez.thermalhud

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Canvas-drawn overlay (cheap: redraws once per second). Compact pill / expanded card.
 * Drag anywhere, tap to expand/collapse, pinch to resize, or drag the corner grip of the card.
 */
@SuppressLint("ViewConstructor")
class HudOverlayView(
    ctx: Context,
    private val wm: WindowManager,
    private val lp: WindowManager.LayoutParams,
) : View(ctx) {

    private var st = HudState()
    private var scale = 1f
    private var expanded = false
    private val dens = resources.displayMetrics.density
    private val sdens = resources.displayMetrics.scaledDensity

    private fun d(v: Float) = v * dens * scale
    private fun sp(v: Float) = v * sdens * scale

    // colors
    private val cFps = Color.rgb(0x46, 0xE6, 0x96)
    private val cCpu = Color.rgb(0xFF, 0xBE, 0x46)
    private val cBat = Color.rgb(0x50, 0xC8, 0xFF)
    private val cLabel = Color.rgb(0xA6, 0xAA, 0xBA)
    private val cTrack = Color.rgb(0x2A, 0x2D, 0x3A)

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(179, 0x0E, 0x10, 0x18) }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.rgb(0x50, 0x54, 0x6A)
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cLabel; typeface = Typeface.DEFAULT }
    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD }
    private val unit = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cLabel }
    private val header = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x9A, 0x9E, 0xB0); typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.08f
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x70, 0x74, 0x8A); strokeCap = Paint.Cap.ROUND }

    private val rect = RectF()
    private val path = Path()

    init { applyScale() }

    fun setHudScale(s: Float) {
        val c = s.coerceIn(Prefs.MIN_SCALE, Prefs.MAX_SCALE)
        if (abs(c - scale) < 0.001f) return
        scale = c
        applyScale()
        requestLayout(); invalidate()
    }

    private fun applyScale() {
        border.strokeWidth = max(1f, d(1f))
        label.textSize = sp(11.5f)
        value.textSize = sp(17f)
        big.textSize = sp(30f)
        unit.textSize = sp(13f)
        header.textSize = sp(11f)
        line.strokeWidth = max(1f, d(1.6f))
        grip.strokeWidth = max(1f, d(1.4f))
        bg.color = if (expanded) Color.argb(205, 0x0E, 0x10, 0x18) else Color.argb(179, 0x0E, 0x10, 0x18)
    }

    fun update(s: HudState) {
        st = s
        invalidate()
    }

    // ------------------------------------------------------------------ formatting

    private fun fpsText() = st.fps?.roundToInt()?.toString() ?: "--"
    private fun tShort(v: Double?) = if (v == null) "--" else "${v.roundToInt()}°"
    private fun tLong(v: Double?) = if (v == null) "--" else String.format("%.1f", v)

    // ------------------------------------------------------------------ measure

    private val padH get() = d(16f)
    private val itemGap get() = d(18f)
    private val dotR get() = d(4f)

    private fun compactSize(): Pair<Int, Int> {
        val slotFps = max(value.measureText("188"), value.measureText(fpsText()))
        val slotT = value.measureText("88°")
        val lw = label.measureText("FPS") + label.measureText("CPU") + label.measureText("BAT")
        val w = padH * 2 + 3 * (dotR * 2 + d(7f) + d(6f)) + lw + slotFps + 2 * slotT + 2 * itemGap
        return Pair(w.roundToInt(), d(40f).roundToInt())
    }

    private val cardW get() = d(250f)
    private val sectionH get() = d(76f)
    private fun cardSize(): Pair<Int, Int> {
        val h = d(18f) + d(16f) + d(14f) + 3 * sectionH + d(10f)
        return Pair(cardW.roundToInt(), h.roundToInt())
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val (w, h) = if (expanded) cardSize() else compactSize()
        setMeasuredDimension(w, h)
    }

    // ------------------------------------------------------------------ draw

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val half = border.strokeWidth / 2
        rect.set(half, half, w - half, h - half)
        if (!expanded) {
            val r = (h - half * 2) / 2
            c.drawRoundRect(rect, r, r, bg)
            c.drawRoundRect(rect, r, r, border)
            drawCompact(c, h)
        } else {
            val r = d(22f)
            c.drawRoundRect(rect, r, r, bg)
            c.drawRoundRect(rect, r, r, border)
            drawCard(c, w, h)
        }
    }

    private fun drawCompact(c: Canvas, h: Float) {
        var x = padH
        val cy = h / 2
        val base = cy - (value.descent() + value.ascent()) / 2
        val lbase = cy - (label.descent() + label.ascent()) / 2
        val slotFps = max(value.measureText("188"), value.measureText(fpsText()))
        val slotT = value.measureText("88°")
        fun item(color: Int, l: String, v: String, slot: Float) {
            dot.color = color
            c.drawCircle(x + dotR, cy, dotR, dot)
            x += dotR * 2 + d(7f)
            c.drawText(l, x, lbase, label)
            x += label.measureText(l) + d(6f)
            c.drawText(v, x, base, value)
            x += slot + itemGap
        }
        item(cFps, "FPS", fpsText(), slotFps)
        item(cCpu, "CPU", tShort(st.cpu), slotT)
        item(cBat, "BAT", tShort(st.bat), slotT)
    }

    private fun drawCard(c: Canvas, w: Float, h: Float) {
        val left = d(18f); val right = w - d(18f)
        var y = d(18f) + d(12f)
        c.drawText("THERMAL HUD", left, y, header)
        // status dot: green = live via Shizuku, amber = partial, grey = no data
        dot.color = when {
            st.shizuku && st.fps != null && st.cpu != null -> cFps
            st.shizuku || st.cpu != null -> cCpu
            else -> Color.rgb(0x70, 0x74, 0x8A)
        }
        c.drawCircle(right - d(4f), y - d(4f), d(5f), dot)
        y += d(16f)

        val fpsMax = max(60f, max(st.fpsHist.filter { !it.isNaN() }.maxOrNull() ?: 0f, 120f))
        section(c, left, right, y, "Frame rate", fpsText(), "fps", cFps, st.fpsHist,
            st.fps?.let { (it / fpsMax).toFloat() }, 10f)
        y += sectionH
        section(c, left, right, y, "CPU temp", tLong(st.cpu), "°C", cCpu, st.cpuHist,
            st.cpu?.let { ((it - 20) / 80).toFloat() }, 4f)
        y += sectionH
        section(c, left, right, y, "Battery temp", tLong(st.bat), "°C", cBat, st.batHist,
            st.bat?.let { ((it - 20) / 30).toFloat() }, 2f)

        // resize grip (bottom-right)
        val gx = w - d(10f); val gy = h - d(10f)
        c.drawLine(gx - d(10f), gy, gx, gy - d(10f), grip)
        c.drawLine(gx - d(5f), gy, gx, gy - d(5f), grip)
    }

    private fun section(
        c: Canvas, left: Float, right: Float, top: Float, title: String, v: String, u: String,
        color: Int, hist: FloatArray, frac: Float?, minRange: Float,
    ) {
        val ly = top + d(14f)
        c.drawText(title, left, ly, label.apply { textSize = sp(12.5f) })
        // sparkline
        val sx0 = left + (right - left) * 0.52f
        spark(c, sx0, right, top + d(3f), top + d(17f), hist, color, minRange)
        val vy = top + d(48f)
        c.drawText(v, left, vy, big)
        c.drawText(u, left + big.measureText(v) + d(5f), vy, unit)
        // bar
        val by = top + d(58f)
        val bh = d(4f)
        bar.color = cTrack
        rect.set(left, by, right, by + bh)
        c.drawRoundRect(rect, bh / 2, bh / 2, bar)
        if (frac != null) {
            bar.color = color
            rect.set(left, by, left + (right - left) * frac.coerceIn(0.02f, 1f), by + bh)
            c.drawRoundRect(rect, bh / 2, bh / 2, bar)
        }
        label.textSize = sp(11.5f)
    }

    private fun spark(c: Canvas, x0: Float, x1: Float, y0: Float, y1: Float, hist: FloatArray, color: Int, minRange: Float) {
        val vals = hist.filter { !it.isNaN() }
        if (vals.size < 2) return
        var lo = vals.minOrNull()!!; var hi = vals.maxOrNull()!!
        if (hi - lo < minRange) { val m = (hi + lo) / 2; lo = m - minRange / 2; hi = m + minRange / 2 }
        val n = hist.size
        val step = (x1 - x0) / max(1, n - 1)
        path.reset()
        var started = false
        for (i in 0 until n) {
            val v = hist[i]
            if (v.isNaN()) { started = false; continue }
            val x = x0 + i * step
            val y = y1 - (v - lo) / (hi - lo) * (y1 - y0)
            if (!started) { path.moveTo(x, y); started = true } else path.lineTo(x, y)
        }
        line.color = color
        line.shader = LinearGradient(x0, 0f, x1, 0f, Color.argb(60, Color.red(color), Color.green(color), Color.blue(color)), color, Shader.TileMode.CLAMP)
        c.drawPath(path, line)
        line.shader = null
    }

    // ------------------------------------------------------------------ touch

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0
    private var startScale = 1f
    private var dragging = false
    private var resizing = false
    private var pinched = false

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean { pinched = true; return true }
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            setHudScale(scale * detector.scaleFactor)
            return true
        }
        override fun onScaleEnd(detector: ScaleGestureDetector) { Prefs.setScale(scale) }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = e.rawX; downRawY = e.rawY
                startX = lp.x; startY = lp.y; startScale = scale
                dragging = false; pinched = false
                resizing = expanded && e.x > width - d(34f) && e.y > height - d(34f)
            }
            MotionEvent.ACTION_MOVE -> {
                if (pinched || e.pointerCount > 1) return true
                val dx = e.rawX - downRawX; val dy = e.rawY - downRawY
                if (!dragging && hypot(dx, dy) > slop) dragging = true
                if (dragging) {
                    if (resizing) {
                        val base = cardW / scale * startScale
                        setHudScale(startScale * (base + dx) / base)
                    } else {
                        lp.x = startX + dx.roundToInt()
                        lp.y = startY + dy.roundToInt()
                        clampAndUpdate()
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (resizing && dragging) Prefs.setScale(scale)
                else if (dragging) { Prefs.posX = lp.x; Prefs.posY = lp.y }
                else if (!pinched) toggle()
                dragging = false; resizing = false
            }
            MotionEvent.ACTION_CANCEL -> { dragging = false; resizing = false }
        }
        return true
    }

    private fun clampAndUpdate() {
        val dm = resources.displayMetrics
        lp.x = lp.x.coerceIn(-width / 2, max(0, dm.widthPixels - width / 2))
        lp.y = lp.y.coerceIn(0, max(0, dm.heightPixels - height / 2))
        try { wm.updateViewLayout(this, lp) } catch (_: Throwable) {}
    }

    private fun toggle() {
        expanded = !expanded
        applyScale()
        requestLayout(); invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { clampAndUpdate() }
    }

    @Suppress("unused")
    private fun clamp01(v: Float) = min(1f, max(0f, v))
}
