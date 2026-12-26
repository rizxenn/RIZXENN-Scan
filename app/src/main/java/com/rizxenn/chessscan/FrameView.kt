package com.rizxenn.chessscan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Overlay layar penuh: kotak yang dipas-kan ke papan + panah langkah terbaik.
 * ADJUST  = kotak bisa digeser/diubah ukurannya (menangkap sentuhan), ada kisi 8x8.
 * PASS    = tembus sentuhan; hanya siku kecil di luar papan dan panah.
 */
class FrameView(context: Context) : View(context) {
    enum class Mode { ADJUST, PASS }

    var mode = Mode.PASS
        set(value) {
            field = value
            invalidate()
        }

    /** Kotak papan dalam koordinat view. */
    val rect = RectF()

    var arrowFrom = -1
    var arrowTo = -1
    var showArrow = true
    var suppressArrow = false
    var suppressAll = false
    var borderColor = Color.rgb(0, 200, 255)
        set(value) {
            field = value
            invalidate()
        }

    private val d = resources.displayMetrics.density
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 0, 200, 255); strokeWidth = 1f * d; style = Paint.Style.STROKE
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 3f * d; style = Paint.Style.STROKE
    }
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2.5f * d; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 255, 255, 255); style = Paint.Style.FILL
    }
    private val handleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 150, 200); strokeWidth = 2f * d; style = Paint.Style.STROKE
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 14f * d; textAlign = Paint.Align.CENTER
        setShadowLayer(4f * d, 0f, 0f, Color.BLACK)
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 255, 170, 0); style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT
    }
    private val arrowFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 255, 170, 0); style = Paint.Style.FILL
    }

    private var drag = 0 // 0 tidak ada, 1 geser, 2 TL, 3 TR, 4 BL, 5 BR
    private var lastX = 0f
    private var lastY = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (rect.isEmpty() && w > 0 && h > 0) {
            val side = min(w, h) * 0.86f
            rect.set((w - side) / 2f, (h - side) / 2f, (w + side) / 2f, (h + side) / 2f)
        }
    }

    /** Kotak papan dalam koordinat layar (piksel). */
    fun screenRect(): RectF {
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        return RectF(rect.left + loc[0], rect.top + loc[1], rect.right + loc[0], rect.bottom + loc[1])
    }

    /** Pasang kotak dari koordinat layar. */
    fun setScreenRect(l: Float, t: Float, r: Float, b: Float) {
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        rect.set(l - loc[0], t - loc[1], r - loc[0], b - loc[1])
        invalidate()
    }

    fun setArrow(from: Int, to: Int) {
        arrowFrom = from
        arrowTo = to
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (suppressAll) return
        val r = rect
        if (r.isEmpty()) return
        if (mode == Mode.ADJUST) {
            val s = r.width() / 8f
            for (i in 1..7) {
                canvas.drawLine(r.left + i * s, r.top, r.left + i * s, r.bottom, gridPaint)
                canvas.drawLine(r.left, r.top + i * s, r.right, r.top + i * s, gridPaint)
            }
            borderPaint.color = borderColor
            canvas.drawRect(r, borderPaint)
            for (p in corners()) {
                canvas.drawCircle(p[0], p[1], 13f * d, handleFill)
                canvas.drawCircle(p[0], p[1], 13f * d, handleRing)
            }
            canvas.drawText("Pas-kan kotak ke papan, lalu tekan ON", r.centerX(), max(24f * d, r.top - 14f * d), textPaint)
        } else {
            bracketPaint.color = borderColor
            val g = 4f * d
            val len = 18f * d
            val l = r.left - g
            val t = r.top - g
            val rr = r.right + g
            val b = r.bottom + g
            canvas.drawLine(l, t, l + len, t, bracketPaint); canvas.drawLine(l, t, l, t + len, bracketPaint)
            canvas.drawLine(rr, t, rr - len, t, bracketPaint); canvas.drawLine(rr, t, rr, t + len, bracketPaint)
            canvas.drawLine(l, b, l + len, b, bracketPaint); canvas.drawLine(l, b, l, b - len, bracketPaint)
            canvas.drawLine(rr, b, rr - len, b, bracketPaint); canvas.drawLine(rr, b, rr, b - len, bracketPaint)
            if (showArrow && !suppressArrow && arrowFrom in 0..63 && arrowTo in 0..63) drawArrow(canvas)
        }
    }

    private fun drawArrow(canvas: Canvas) {
        val s = rect.width() / 8f
        val x0 = rect.left + (arrowFrom % 8 + 0.5f) * s
        val y0 = rect.top + (arrowFrom / 8 + 0.5f) * s
        val x1 = rect.left + (arrowTo % 8 + 0.5f) * s
        val y1 = rect.top + (arrowTo / 8 + 0.5f) * s
        val ang = atan2(y1 - y0, x1 - x0)
        val head = 0.30f * s
        val hw = 0.22f * s
        val bx = x1 - head * cos(ang)
        val by = y1 - head * sin(ang)
        arrowPaint.strokeWidth = max(3f * d, 0.07f * s)
        canvas.drawLine(x0, y0, bx, by, arrowPaint)
        val px = -sin(ang)
        val py = cos(ang)
        val path = Path()
        path.moveTo(x1, y1)
        path.lineTo(bx + px * hw / 2f, by + py * hw / 2f)
        path.lineTo(bx - px * hw / 2f, by - py * hw / 2f)
        path.close()
        canvas.drawPath(path, arrowFill)
    }

    private fun corners(): List<FloatArray> = listOf(
        floatArrayOf(rect.left, rect.top), floatArrayOf(rect.right, rect.top),
        floatArrayOf(rect.left, rect.bottom), floatArrayOf(rect.right, rect.bottom)
    )

    private fun hit(x: Float, y: Float): Int {
        val reach = 34f * d
        val cs = corners()
        for (i in cs.indices) if (abs(x - cs[i][0]) < reach && abs(y - cs[i][1]) < reach) return 2 + i
        return if (rect.contains(x, y)) 1 else 0
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (mode != Mode.ADJUST) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                drag = hit(e.x, e.y)
                lastX = e.x
                lastY = e.y
                return drag != 0
            }
            MotionEvent.ACTION_MOVE -> {
                if (drag == 1) {
                    rect.offset(e.x - lastX, e.y - lastY)
                } else if (drag >= 2) {
                    resizeCorner(e.x, e.y)
                }
                lastX = e.x
                lastY = e.y
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drag = 0
        }
        return true
    }

    private fun resizeCorner(x: Float, y: Float) {
        val left = drag == 2 || drag == 4
        val top = drag == 2 || drag == 3
        val ax = if (left) rect.right else rect.left
        val ay = if (top) rect.bottom else rect.top
        val side = max(max(abs(x - ax), abs(y - ay)), 80f * d)
        val nl = if (left) ax - side else ax
        val nr = if (left) ax else ax + side
        val nt = if (top) ay - side else ay
        val nb = if (top) ay else ay + side
        rect.set(nl, nt, nr, nb)
    }
}
